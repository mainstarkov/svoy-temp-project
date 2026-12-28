const adminSite = document.body.hasAttribute('data-admin-site') || location.hostname==='admin.svtp.duckdns.org';
document.body.toggleAttribute('data-admin-site',adminSite);
const coachApp = document.body.dataset.app==='coach';
const accountWorkspace = document.body.dataset.workspace==='account';
if(coachApp && accountWorkspace){
  const brand=document.querySelector('body > header .brand-mark + strong');
  if(brand)brand.textContent='Тренерская';
}
if (accountWorkspace && !adminSite) {
  const authResult = new URLSearchParams(location.search).get('auth');
  if (authResult) {
    try {
      const flow = sessionStorage.getItem('svoy-athlete-auth-flow');
      if (flow && authResult==='second_factor') location.replace('/account?aspart='+encodeURIComponent(flow)+'#factor');
      else sessionStorage.removeItem('svoy-athlete-auth-flow');
      if (flow && ['signed_in','welcome'].includes(authResult)) {
        location.replace('/auth/finish?state=' + encodeURIComponent(flow));
      }
    } catch {}
  }
}
const workspaceUrl = '/account';
if (accountWorkspace && new URLSearchParams(location.search).has('settings')) {
  const query = new URLSearchParams(location.search);
  query.delete('settings');
  const search = query.toString();
  history.replaceState(null, '', location.pathname + (search ? `?${search}` : '') + location.hash);
}
const accountHref = route => (accountWorkspace?'':workspaceUrl)+'#'+route;
const view = document.querySelector('#view');
const nav = document.querySelector('#nav');
const themePreference = matchMedia('(prefers-color-scheme: dark)');
const themeControl = document.querySelector('#landing-theme');
let chosenTheme, chosenTextSize, limitMotion=false, enterToSend=true;
try {
  chosenTheme = localStorage.getItem('svoy-landing-theme');
  chosenTextSize = localStorage.getItem('svoy-text-size');
  limitMotion = localStorage.getItem('svoy-limit-motion')==='true';
  enterToSend = localStorage.getItem('svoy-enter-to-send')!=='false';
} catch {}
document.documentElement.toggleAttribute('data-limit-motion',limitMotion);
document.documentElement.dataset.workspaceText = chosenTextSize || 'normal';
function updateLandingTheme() {
  const dark = chosenTheme==='light'||chosenTheme==='dark' ? chosenTheme === 'dark' : themePreference.matches;
  document.documentElement.dataset.landingTheme = dark ? 'dark' : 'light';
  if (themeControl) {
    themeControl.setAttribute('aria-pressed', String(dark));
    const symbol=dark
      ? '<circle cx="12" cy="12" r="4"/><path d="M12 2v2m0 16v2M2 12h2m16 0h2M5 5l1.5 1.5m11 11L19 19M5 19l1.5-1.5m11-11L19 5"/>'
      : '<path d="M21 13a9 9 0 1 1-10-10 8 8 0 0 0 10 10Z"/>';
    themeControl.innerHTML=`<svg width="22" height="22" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">${symbol}</svg>`;
  }
}
function setTheme(theme) {
  chosenTheme=theme;
  try { localStorage.setItem('svoy-landing-theme',theme); } catch {}
  if (document.startViewTransition && !limitMotion && !matchMedia('(prefers-reduced-motion: reduce)').matches) {
    document.startViewTransition(updateLandingTheme);
  } else {
    updateLandingTheme();
  }
}
themeControl?.addEventListener('click', () => {
  setTheme(document.documentElement.dataset.landingTheme === 'dark' ? 'light' : 'dark');
});
themePreference.addEventListener('change', updateLandingTheme);
updateLandingTheme();

const notice = document.querySelector('#notice');
let metroStations = [];
const statuses = {pending:'На согласовании',confirmed:'Подтверждена',declined:'Отклонена',cancelled:'Отменена',expired:'Истекла'};
const money = n => new Intl.NumberFormat('ru-RU').format(n)+' ₽';
const formatKm = new Intl.NumberFormat('ru-RU',{style:'unit',unit:'kilometer',maximumFractionDigits:1});
const date = value => new Intl.DateTimeFormat('ru-RU',{dateStyle:'medium',timeStyle:'short',timeZone:'Europe/Moscow'}).format(new Date(value));
const esc = value => String(value).replace(/[&<>"']/g,char => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'})[char]);
let state, requestNumber = 0;
const filter = {progress:0,customSport:false,station:'', center:null, radius:3, sport:'', direction:'visit', located:false, confirmed:false, pendingSignIn:false};
const areaKey = 'svoy-temp-search-area';
function restoreArea() {
  try {
    const saved = JSON.parse(sessionStorage.getItem(areaKey));
    if (saved?.located) { sessionStorage.removeItem(areaKey); return; }
    if (!saved || (!saved.sport && !saved.customSport) || ![1,2,3].includes(saved.progress)) return;
    if (saved.progress===1 || (Array.isArray(saved.center) && saved.center.length===2 && saved.center.every(Number.isFinite)
      && Number.isFinite(saved.radius) && saved.radius>=1 && saved.radius<=25)) {
      Object.assign(filter,saved);
      if (filter.station && filter.center) {
        const samePoint = ([lat,lng]) => lat===filter.center[0] && lng===filter.center[1];
        const sameStation = ([,lat,lng,,,previous]) => samePoint([lat,lng]) || !!previous && samePoint(previous);
        const savedIndex = Number(filter.station);
        const index = metroStations[savedIndex] && sameStation(metroStations[savedIndex])
          ? savedIndex : metroStations.findIndex(sameStation);
        filter.station=index<0?'':String(index);
        if (index>=0) filter.center=metroStations[index].slice(1,3);
      }
      if (!filter.station && filter.center) resetSearch(filter.sport,filter.customSport);
    }
  } catch { /* The search still works without browser storage. */ }
}
function rememberArea() {
  try { sessionStorage.setItem(areaKey,JSON.stringify(filter)); } catch {}
}
function resetSearch(sport='',customSport=false) {
  Object.assign(filter,{progress:sport||customSport?1:0,customSport,sport,station:'',center:null,radius:3,direction:'visit',located:false,confirmed:false,pendingSignIn:false});
  rememberArea();
}
function permittedSearchStep(step) {
  if (step==='custom') return filter.customSport && filter.progress ? 'custom' : '';
  if (!filter.progress) return '';
  if (!filter.sport) return filter.customSport?'custom':'';
  if (step==='area') return 'area';
  if (step==='radius' || step==='results') {
    if (!filter.center || filter.progress<2) return 'area';
    return step==='results' && filter.progress<3 ? 'radius' : step;
  }
  return '';
}
const page = () => {
  const hash = location.hash.slice(1);
  const ready=accountWorkspace && !adminSite && state.user?.role===(coachApp?'coach':'athlete')
    && !state.user.needsAthleteProfile && !state.user.needsCoachProfile;
  return (hash || (ready?'home':'')).split('/');
};
async function api(path, payload) {
  const sessionVersion = workspaceSessionVersion;
  const request = () => fetch('/api/'+path, payload === undefined ? {} : {
    method:'POST', headers:{'Content-Type':'application/json'}, body:JSON.stringify(payload)
  });
  let response = await request();
  if (response.status===401 && path!=='state' && state?.user) {
    const restored = sessionVersion!==workspaceSessionVersion || await recoverWorkspaceSession();
    if (restored && payload===undefined && state.user) response=await request();
  }
  const result = await response.json().catch(()=>null);
  if (!response.ok) throw Object.assign(new Error(result?.error || 'Сервис временно недоступен. Попробуйте ещё раз.'),{status:response.status});
  return result;
}
async function refresh() {
  const request = ++requestNumber;
  const updated = await api('state');
  if (request !== requestNumber) return;
  if(state?.user?.id!==updated.user?.id){
    catalogStops=[];
    for(const key of Object.keys(catalogFilters))delete catalogFilters[key];
  }
  state = updated;
  if (chatListCache?.userId!==state.user?.id) chatListCache=undefined;
  if (accountWorkspace && !adminSite && state.user) {
    if (!chatListCache?.items) void loadChatList().catch(()=>{});
    void loadSignInAccount().catch(()=>{});
  }
}
const searchText = value => value.toLocaleLowerCase('ru').replaceAll('ё','е').trim();
function sportChoices() {
  const values = new Map([...(state.sportTypes||[]),...state.coaches.map(coach=>coach.sport)].map(sport=>[searchText(sport),sport]));
  return [...values.values()].sort((a,b)=>a.localeCompare(b,'ru'));
}
function sportOptions(mode,query,selected) {
  const terms=searchText(query).split(/\s+/);
  const sports=sportChoices().filter(sport=>(mode!=='search'||sport!=='Другое') && terms.every(term=>searchText(sport).includes(term)));
  const priority=['Бокс','Фитнес','Плавание','Бег','Йога','Теннис','Футбол','ММА'];
  if(mode==='search' && !query.trim()){
    const rank=s=>priority.includes(s)?priority.indexOf(s):priority.length;
    sports.sort((a,b)=>rank(a)-rank(b));
  }
  const grouped=mode==='search' && !query.trim();
  const split=grouped?sports.findIndex(s=>!priority.includes(s)):-1;
  const buttons=sports.map((sport,i)=>`${grouped && i===0 && split!==0?'<strong class="sport-group">Популярные</strong>':''}${i===split?'<strong class="sport-group">По алфавиту</strong>':''}<button type="button" data-sport-choice="${esc(sport)}" aria-pressed="${searchText(selected)===searchText(sport)}">${esc(sport)}</button>`).join('');
  const empty='<p class="muted">'+(mode==='coach'?'Совпадений нет. Можно оставить свой вариант.':'Совпадений нет.')+'</p>';
  return (buttons||empty)+(mode==='search'?`<button class="other-sport-choice" type="button" data-sport-choice="Другое" aria-pressed="${selected==='Другое'}">Другое</button>`:'');
}

function sportPicker(mode,selected='') {
  const coach=mode==='coach';
  const id=coach?'coach-sport':'search-sport-query';
  return `<div class="sport-picker" data-sport-picker="${mode}">
    <label for="${id}">${coach?'Вид спорта':'Поиск по виду спорта'}</label>
    <input id="${id}" data-sport-query type="search" placeholder="${coach?'Например, плавание':'Найти вид спорта'}" autocomplete="off"
      ${coach?`name="sport" maxlength="40" required value="${esc(selected)}"`:'maxlength="80"'}>
    <div class="sport-options" role="group" aria-label="Варианты спорта">${sportOptions(mode,'',selected)}</div>
  </div>`;
}

const metroFor = coach => coach.place==='Парк Горького' ? 'Парк культуры' : coach.place;
function samplePortrait(photo){
  return `<span class="winter-avatar"><img src="${esc(photo)}" alt="" decoding="async"></span>`;
}
function trainerCard(coach, source='') {
    const photo = coach.hasPhoto ? '/photo/'+encodeURIComponent(coach.id) : coach.samplePhoto;
    const initials=(coach.name||'').trim().split(/\s+/).slice(0,2).map(s=>s.charAt(0)).join('');
    const years=Number(coach.years);
    const experience=coach.years!==undefined && coach.years!==null && coach.years!=='' && Number.isInteger(years) && years>=0 && years<=80
      ? `Стаж · ${years} ${years%100>=11&&years%100<=14?'лет':years%10===1?'год':years%10>=2&&years%10<=4?'года':'лет'}` : '';
    return `<article class="trainer-card coach-tile">
      <div class="tile-identity">${coach.samplePhoto?samplePortrait(photo):photo?`<img src="${esc(photo)}" alt="" loading="lazy" decoding="async">`:`<span class="coach-initials" aria-hidden="true">${esc(initials)}</span>`}
        <div><span class="discipline">${esc(coach.sport)}</span>
        <h3><a class="trainer-card-link" href="#trainer/${encodeURIComponent(coach.id)}${source?'/'+source:''}">${esc(coach.name)}</a></h3></div>${favoriteButton(coach)}</div>
      <p class="coach-station">${esc(metroText(coach)||'Место по договорённости')}${Number.isFinite(coach.km)?' · '+formatKm.format(coach.km):''}${coach.samplePhoto?' · Пример анкеты':''}</p>
      ${experience?`<p class="trainer-experience">${esc(experience)}</p>`:''}
      ${coach.specialty?`<p class="trainer-specialty">${esc(coach.specialty)}</p>`:''}
      ${coach.experience?`<p class="trainer-summary">${esc(coach.experience)}</p>`:''}
      <div class="coach-rate"><strong>${esc(trainerRate(coach))}</strong><a class="open-trainer" href="#trainer/${encodeURIComponent(coach.id)}${source?'/'+source:''}">Открыть анкету ${profileIcons.next}</a></div>
      ${coach.samplePhoto?'':`<div class="trainer-reviews" data-coach-reviews="${esc(coach.id)}" aria-label="Отзывы о тренере"></div>`}</article>`;
}

// Only the public feedback fields are displayed. The current API does not expose reviewer identities.
const trainerReviewCache=new Map();
const reviewQueue=[];
let activeReviewRequests=0;
function fetchTrainerReviews(id){
  if(trainerReviewCache.has(id))return trainerReviewCache.get(id);
  const pending=new Promise((resolve,reject)=>{reviewQueue.push({id,resolve,reject});drainTrainerReviews()});
  trainerReviewCache.set(id,pending);
  pending.catch(()=>trainerReviewCache.delete(id));
  return pending;
}
function drainTrainerReviews(){
  while(activeReviewRequests<3 && reviewQueue.length){
    const {id,resolve,reject}=reviewQueue.shift();activeReviewRequests++;
    api('coach-reviews?id='+encodeURIComponent(id)).then(resolve,reject).finally(()=>{activeReviewRequests--;drainTrainerReviews()});
  }
}
function hydrateTrainerReviews(host){
  if(host.dataset.started)return;
  host.dataset.started='1';
  fetchTrainerReviews(host.dataset.coachReviews).then(data=>{
    if(!host.isConnected)return;
    const items=Array.isArray(data?.items)?data.items:[];
    if(!items.length){host.innerHTML='<p class="trainer-reviews-empty">Пока нет отзывов</p>';return}
    const average=Number(data.average);
    host.innerHTML=`<div class="trainer-reviews-heading"><strong>Отзывы</strong>${Number.isFinite(average)?`<span>★ ${esc(average.toFixed(1))} · ${items.length}</span>`:''}</div>`+
      items.slice(0,3).map(r=>{
        const count=Math.max(0,Math.min(5,Math.floor(Number(r.stars)||0)));
        const timestamp=Number(r.at);
        const when=Number.isFinite(timestamp) && timestamp>0 && !Number.isNaN(new Date(timestamp).getTime())
          ? new Date(timestamp).toLocaleDateString('ru-RU',{day:'numeric',month:'long',year:'numeric'}) : '';
        return `<div class="trainer-review"><span class="trainer-review-avatar" aria-hidden="true">${workspaceIcons.profile}</span><div class="trainer-review-body"><div class="trainer-review-meta"><strong>Спортсмен</strong>${when?`<time datetime="${new Date(timestamp).toISOString()}">${esc(when)}</time>`:''}</div><span class="trainer-review-stars" aria-label="${count} из 5">${'★'.repeat(count)}${'☆'.repeat(5-count)}</span>${r.text?`<p>${esc(r.text)}</p>`:''}</div></div>`;
      }).join('');
  }).catch(()=>{if(host.isConnected)host.hidden=true});
}
const trainerReviewObserver='IntersectionObserver' in window ? new IntersectionObserver(entries=>{
  for(const entry of entries)if(entry.isIntersecting){trainerReviewObserver.unobserve(entry.target);hydrateTrainerReviews(entry.target)}
},{rootMargin:'300px'}) : null;
function observeTrainerReviews(root=document){
  const hosts=[];
  if(root.nodeType===1 && root.matches('[data-coach-reviews]:not([data-observed])'))hosts.push(root);
  root.querySelectorAll?.('[data-coach-reviews]:not([data-observed])').forEach(host=>hosts.push(host));
  hosts.forEach(host=>{
    host.dataset.observed='1';
    if(trainerReviewObserver)trainerReviewObserver.observe(host);else hydrateTrainerReviews(host);
  });
}
new MutationObserver(records=>{
  for(const record of records){
    for(const node of record.addedNodes)if(node.nodeType===1)observeTrainerReviews(node);
    if(trainerReviewObserver)for(const node of record.removedNodes)if(node.nodeType===1){
      const clear=host=>{trainerReviewObserver.unobserve(host);if(!host.dataset.started)delete host.dataset.observed};
      if(node.matches('[data-coach-reviews]'))clear(node);
      node.querySelectorAll('[data-coach-reviews]').forEach(clear);
    }
  }
}).observe(document.body,{childList:true,subtree:true});
observeTrainerReviews();
function catalogSports(){
  // The server only accepts requests for sports in the published catalog.
  return [...new Set(state.coaches.filter(c=>!c.samplePhoto && c.sport).map(c=>c.sport))].sort((a,b)=>a.localeCompare(b,'ru'));
}
// Keep samples out of the signed-in state and all booking, chat and request selectors.
const examples=()=>typeof winterCoaches==='function'?winterCoaches():[];
const directory=()=>[...state.coaches.filter(c=>!c.samplePhoto),...examples()];
function matchTrainer(coach,query){
  if(!query)return true;
  const words=searchText(query).replace(/^(?:метро\s+|м[.]\s*)/u,'').split(/[\s,./–—-]+/).filter(Boolean);
  const fields=searchText([coach.name,coach.sport,coach.specialty,coach.place,metroText(coach)].join(' '));
  return words.every(word=>fields.includes(word));
}
function trainerRate(coach){
  return coach.negotiable?'Цена по договорённости':coach.price!=null?money(coach.price)+' за 60 мин':'Цена не указана';
}
function catalogHash(q='',n=1){
  return '#catalog/'+n+'/q/'+encodeURIComponent(q.trim().slice(0,100).replace(/[\uD800-\uDFFF]/gu,''));
}
function finderField(catalog=false){
  return `<div class="finder-field">
    ${menuIcons.search}
    <input type="search" ${catalog?'id="catalog-query" aria-controls="catalog-results"':'aria-controls="finder-hits"'}
      autocomplete="off" maxlength="100" aria-label="Вид спорта, станция метро или имя тренера"
      placeholder="${catalog?'Спорт, метро, имя':'Спорт, метро или имя'}" enterkeyhint="search">
    <button type="button" data-clear-finder aria-label="Очистить поиск">${menuIcons.x}</button>
  </div>`;
}
// The compact bar follows the active search without replacing its input or filter state.
const compactSearch=document.createElement('form');
compactSearch.className='compact-trainer-search';
compactSearch.setAttribute('role','search');
compactSearch.setAttribute('aria-label','Быстрый поиск тренеров');
compactSearch.setAttribute('aria-hidden','true');
compactSearch.inert=true;
compactSearch.hidden=true;
compactSearch.innerHTML=`<span aria-hidden="true"><svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round"><circle cx="11" cy="11" r="7"></circle><path d="m16 16 4 4"></path></svg></span><input type="search" maxlength="100" autocomplete="off" aria-label="Спорт, метро или имя тренера" placeholder="Спорт, метро или имя"><button type="submit" aria-label="Посмотреть тренеров"><svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M5 12h14m-6-6 6 6-6 6"></path></svg></button>`;
if (!adminSite) document.body.append(compactSearch);
const compactInput=compactSearch.querySelector('input');
let compactFrame=0;
function activeTrainerField(){
  return view.querySelector('#catalog-query, [data-finder] input');
}
function updateCompactSearch(){
  compactFrame=0;
  // Never render an unstyled form if a stylesheet is missing or stale.
  if(adminSite || getComputedStyle(compactSearch).position!=='fixed') {
    compactSearch.hidden=true;
    compactSearch.inert=true;
    compactSearch.setAttribute('aria-hidden','true');
    return;
  }
  compactSearch.hidden=false;
  const field=activeTrainerField();
  const box=field?.closest('.finder-field');
  const rect=box?.getBoundingClientRect();
  const viewportTop=box?.closest('main')?.getBoundingClientRect().top ?? 0;
  const headerBottom=document.querySelector('body > header')?.getBoundingClientRect().bottom || 0;
  compactSearch.style.setProperty('--compact-header-bottom',Math.max(0,headerBottom)+'px');
  const show=!!rect && !document.querySelector('dialog[open]') &&
    (document.activeElement===compactInput || (rect.bottom<viewportTop+8 && document.activeElement!==field));
  if(!show && document.activeElement===compactInput)compactInput.blur();
  compactSearch.classList.toggle('visible',show);
  compactSearch.inert=!show;
  compactSearch.setAttribute('aria-hidden',String(!show));
  if(show && document.activeElement!==compactInput && compactInput.value!==field.value)compactInput.value=field.value;
}
function queueCompactSearch(){
  if(!compactFrame)compactFrame=requestAnimationFrame(updateCompactSearch);
}
document.addEventListener('scroll',queueCompactSearch,true);
window.addEventListener('resize',queueCompactSearch);
window.addEventListener('load',queueCompactSearch);
window.addEventListener('hashchange',queueCompactSearch);
document.addEventListener('focusin',queueCompactSearch);
document.addEventListener('focusout',queueCompactSearch);
new MutationObserver(queueCompactSearch).observe(view,{childList:true,subtree:true});
queueCompactSearch();
compactInput.addEventListener('input',()=>{
  const field=activeTrainerField();
  if(!field)return;
  field.value=compactInput.value;
  field.dispatchEvent(new Event('input',{bubbles:true}));
});
compactSearch.addEventListener('submit',event=>{
  event.preventDefault();
  const field=activeTrainerField();
  if(!field)return;
  if(field.id==='catalog-query'){
    field.value=compactInput.value;
    updateCatalog(true);
    compactInput.blur();
    document.getElementById('catalog-results')?.scrollIntoView({behavior:limitMotion?'auto':'smooth',block:'start'});
  }else{
    const q=compactInput.value.trim();
    startCatalog(q && directory().some(c=>matchTrainer(c,q))?q:'');
  }
});
document.addEventListener('click',event=>{
  const clear=event.target.closest('[data-clear-finder]');
  if(!clear){
    event.target.closest('.finder-field')?.querySelector('input')?.focus({preventScroll:true});
    return;
  }
  const input=clear.parentElement.querySelector('input');
  input.value='';
  input.focus({preventScroll:true});
  input.dispatchEvent(new Event('input',{bubbles:true}));
});
function finder(){
  return `<section class="trainer-finder" aria-labelledby="main-title">
    <div class="finder-copy">
      <div class="finder-title"><div><span>${menuIcons['map-pin']||profileIcon('M20 10c0 5-8 12-8 12S4 15 4 10a8 8 0 1 1 16 0M15 10a3 3 0 1 1-6 0 3 3 0 0 1 6 0')}Москва</span>
      <h1 id="main-title">Найти тренера</h1></div>${rikoFox(5)}</div>
      <form data-finder role="search">
        ${finderField()}
        <button type="submit" class="finder-go">Посмотреть тренеров ${profileIcons.next}</button>
      </form>
      <div id="finder-hits" hidden></div>
      ${accountWorkspace?'':`<a class="fox-link" href="#trail">Путь недели ${profileIcons.next}</a>`}
    </div>
  </section>`;
}
function suggestTrainers(field){
  const hits=document.getElementById('finder-hits'),q=field.value.trim();
  hits.hidden=!q;
  hits.replaceChildren();
  if(!q)return;
  const matches=directory().filter(c=>matchTrainer(c,q));
  hits.innerHTML='<div role="status">'+(matches.length?'Найдено тренеров · '+matches.length:'Никого не нашли. Измените запрос или посмотрите всех тренеров.')+'</div>'+
    matches.slice(0,3).map(c=>`<a href="${accountHref('trainer/'+encodeURIComponent(c.id)+'/finder')}">
      <span><strong>${esc(c.name)}${c.samplePhoto?' · Демо':''}</strong>
      <small>${esc([c.sport,metroText(c),trainerRate(c)].filter(Boolean).join(' · '))}</small></span>${profileIcons.next}</a>`).join('');
  field.form.querySelector('.finder-go').firstChild.textContent=matches.length?'Посмотреть тренеров ':'Все тренеры ';
}
document.addEventListener('input',event=>{
  if(event.target.matches('[data-finder] input')){
    event.target.form.querySelector('.finder-go').firstChild.textContent='Посмотреть тренеров ';
    suggestTrainers(event.target);
  }
  if(event.target.id==='catalog-query')updateCatalog(true);
});
function startCatalog(q){
  for(const key of Object.keys(catalogFilters))delete catalogFilters[key];
  catalogStops=[];
  const hash=catalogHash(q);
  if(accountWorkspace)move(hash);else location.assign('/account'+hash);
}
function catalogPage() {
  const sports=[...new Set(directory().map(c=>c.sport).filter(Boolean))].sort((a,b)=>a.localeCompare(b,'ru'));
  return `<a class="button page-back" href="${state.user?(accountWorkspace?'#home':workspaceUrl):'/'}">${backIcon} На главную</a><div class="row catalog-heading"><h1>Все тренеры</h1><div class="catalog-actions"><a class="button" href="#home/map">${profileIcon('m3 5 6-2 6 2 6-2v16l-6 2-6-2-6 2zM9 3v16M15 5v16')}На карте</a>
      <a class="button" href="${state.user?'#search':'/#search'}">${profileIcon('M20 10c0 5-8 12-8 12S4 15 4 10a8 8 0 1 1 16 0M15 10a3 3 0 1 1-6 0 3 3 0 1 1 6 0')}<span><span class="area-verb">Подобрать </span>по району</span></a></div></div>
    <div class="catalog-toolbar svoy-catalog-controls" ${directory().length?'':'hidden'}>
      ${finderField(true)}
      <button type="button" id="catalog-toggle" aria-expanded="false" aria-controls="catalog-fields">${workspaceIcons.settings}<span>Фильтры</span></button>
      <div id="catalog-fields">
      <label>Спорт<select id="catalog-sport"><option value="">Все виды</option>${sports.map(sport=>`<option>${esc(sport)}</option>`).join('')}</select></label>
      <label>Станция метро<input id="catalog-metro" type="search" placeholder="Например, Динамо"></label>
      <label>Порядок<select id="catalog-order"><option value="">По умолчанию</option><option value="price">Сначала дешевле</option><option value="experience">По стажу</option></select></label>
      <button type="button" data-stops="catalog">Метро рядом</button></div><div class="catalog-summary"><p id="catalog-count" role="status"></p><button id="catalog-reset" type="button" hidden>Сбросить фильтры</button></div>
    </div>
    <div id="catalog-results" class="catalog-sections"></div>
    <nav id="catalog-pages" aria-label="Страницы каталога" hidden></nav>
`;
}
const catalogFilters={};
let catalogStops=[];
function updateCatalog(changed=false) {
  const box=document.getElementById('catalog-query');
  const [,,mode,query]=page();
  if(!box.dataset.ready && mode==='q'){
    try{catalogFilters['catalog-query']=decodeURIComponent(query||'').slice(0,100)}
    catch{catalogFilters['catalog-query']=''}
  }
  for(const key of ['catalog-query','catalog-sport','catalog-order','catalog-metro']){
    const field=document.getElementById(key);
    if(!field.dataset.ready && catalogFilters[key])field.value=catalogFilters[key];
    field.dataset.ready='1';
    catalogFilters[key]=field.value;
  }
  const q=box.value.trim();
  if(changed)history.replaceState(history.state,'',catalogHash(q));
  const sport=document.querySelector('#catalog-sport').value;
  const metro=searchText(document.querySelector('#catalog-metro').value.trim());
  const order=document.querySelector('#catalog-order').value;
  const reset=document.getElementById('catalog-reset');
  const toggle=document.getElementById('catalog-toggle');
  const filterCount=[sport,metro||catalogStops.length,order].filter(Boolean).length;
  document.querySelector('[data-stops="catalog"]').textContent=catalogStops.length?stopSummary(catalogStops):'Выбрать станции · рядом или вручную';
  toggle.querySelector('span').textContent=filterCount?'Фильтры · '+filterCount:'Фильтры';
  toggle.dataset.count=filterCount||'';
  toggle.onclick=()=>toggle.setAttribute('aria-expanded',String(toggle.getAttribute('aria-expanded')!=='true'));
  reset.hidden=!filterCount;
  reset.onclick=()=>{
    catalogStops=[];
    for(const id of Object.keys(catalogFilters))document.getElementById(id).value='';
    updateCatalog(true);
  };
  const matches=directory().filter(coach=>matchTrainer(coach,q) && (!sport||coach.sport===sport)
    && (!metro||searchText(metroText(coach)).includes(metro))
    && (!catalogStops.length || catalogStops.some(s=>coach.metroStops?.length ? coach.metroStops.some(t=>s.name===t.name && s.line===t.line) : metroNames(coach).includes(s.name)&&(!coach.stationLine||coach.stationLine===s.line))));
  if (order==='price') matches.sort((a,b)=>Number(a.price)-Number(b.price));
  if (order==='experience') matches.sort((a,b)=>(Number(b.years)||0)-(Number(a.years)||0));
  const saved=state.user?.role==='athlete'?favoriteCoaches():new Set();
  const favorites=matches.filter(coach=>!coach.samplePhoto && saved.has(coach.id));
  const others=matches.filter(coach=>coach.samplePhoto || !saved.has(coach.id));
  const size=10;
  const total=Math.ceil(others.length/size);
  const current=Math.max(1,Math.min(total,Math.floor(Number(page()[1])||1)));
  const start=(current-1)*size;
  const nav=document.querySelector('#catalog-pages');
  nav.hidden=total<2;
  const first=Math.max(1,Math.min(current-2,total-4));
  const links=[];
  const link=(n,text,label)=>`<a href="${catalogHash(q,n)}" aria-label="${label}" ${n===current?'aria-current="page"':''}>${text}</a>`;
  if(current>1)links.push(link(current-1,'‹','Предыдущая страница'));
  for(let n=first;n<=Math.min(total,first+4);n++)links.push(link(n,n,'Страница '+n));
  if(current<total)links.push(link(current+1,'›','Следующая страница'));
  nav.innerHTML=links.join('');
  const results=document.querySelector('#catalog-results');
  document.querySelector('#catalog-count').textContent=total>1?
    `Найдено: ${matches.length} · Страница ${current} из ${total}`:'Найдено: '+matches.length;
  const favoriteMarkup=current===1 && favorites.length
    ? `<section class="catalog-featured" aria-labelledby="catalog-favorites-title"><h2 id="catalog-favorites-title">Избранные тренеры</h2><div class="grid catalog-grid">${favorites.map(coach=>trainerCard(coach,'catalog/'+current)).join('')}</div></section>`
    : '';
  const otherMarkup=others.slice(start,start+size).map(coach=>trainerCard(coach,'catalog/'+current)).join('');
  results.innerHTML=(favoriteMarkup || otherMarkup)
    ? favoriteMarkup+(otherMarkup ? `<section class="catalog-other" aria-labelledby="catalog-other-title">${favorites.length?'<h2 id="catalog-other-title">Все тренеры</h2>':''}<div class="grid catalog-grid">${otherMarkup}</div></section>` : '')
    : `<article class="directory-empty"><h2>${q||sport||metro||catalogStops.length?'Совпадений нет':'Анкет пока нет'}</h2><p>${q||sport||metro||catalogStops.length?'Измените запрос или сбросьте фильтры.':'Здесь появятся тренеры, когда они опубликуют свои анкеты.'}</p>${state.user?.role==='athlete'&&catalogSports().length?'<a class="button" href="#new-request">Создать заявку</a>':''}</article>`;
}

async function updateDownload(){
  const link=view.querySelector('a[data-release]');
  if(!link)return;
  try{
    const response=await fetch('/app-updates/latest.json',{cache:'no-store'});
    if(!response.ok)return;
    const {edition,versionCode,versionName}=await response.json();
    if(!link.isConnected||edition!==link.dataset.release||!Number.isSafeInteger(versionCode)||versionCode<174)return;
    if(edition==='athlete'){
      if(versionCode<215||!/^\d+\.\d+\.\d+$/.test(versionName))return;
      link.firstChild.textContent='Скачать APK · '+versionName+' ';
      link.parentElement.querySelector('[data-release-info]').textContent='Для спортсменов · Сборка '+versionCode+' · Android 8.0+';
    }
    link.href='/app-updates/'+edition+'-'+versionCode+'.apk';
    const info=link.parentElement.querySelector('[data-release-info]');
    if(edition!=='athlete'&&info&&/^\d+\.\d+\.\d+$/.test(versionName))info.textContent='Версия '+versionName+' · Android 8.0 и новее';
  }catch{ /* Keep the last verified APK if the release manifest is unavailable. */ }
}
function landingTrainerShowcase(){
  const coaches=state.coaches.filter(c=>!c.samplePhoto).slice(0,6);
  if(!coaches.length)return '';
  return `<section class="tempo-people" aria-labelledby="tempo-people-title">
    <div class="tempo-people-head"><div><span class="tempo-people-eyebrow">ЛЮДИ, КОТОРЫЕ ВДОХНОВЛЯЮТ</span><h2 id="tempo-people-title">Найди своего тренера</h2><p>Выбери направление и узнай больше о занятиях.</p></div>
    <a class="tempo-people-all" href="/account#catalog">Все тренеры <span aria-hidden="true">↗</span></a></div>
    <div class="tempo-people-grid">${coaches.map((coach,index)=>{
      const name=coach.name||'Тренер';
      const initials=name.trim().split(/\s+/).slice(0,2).map(part=>part.charAt(0)).join('');
      const years=Number(coach.years);
      const experience=coach.years!==undefined && coach.years!==null && coach.years!=='' && Number.isInteger(years) && years>=0 && years<=80
        ? `Стаж ${years} ${years%100>=11&&years%100<=14?'лет':years%10===1?'год':years%10>=2&&years%10<=4?'года':'лет'}` : '';
      const detail=[metroText(coach),experience,trainerRate(coach)].filter(Boolean).join(' · ');
      return `<a class="tempo-person" href="#trainer/${encodeURIComponent(coach.id)}/landing" style="--person-order:${index}">
        ${coach.hasPhoto?`<img src="/photo/${encodeURIComponent(coach.id)}" alt="" loading="lazy" decoding="async">`:`<span class="tempo-person-placeholder" aria-hidden="true">${esc(initials)}</span>`}
        <span class="tempo-person-shade" aria-hidden="true"></span><span class="tempo-person-copy"><small>${esc(coach.sport||'Тренер')}</small><strong>${esc(name)}</strong><span class="tempo-person-details">${esc(detail||'Подробнее о тренировках')}</span><span class="tempo-person-link">Открыть анкету <span aria-hidden="true">↗</span></span></span>
      </a>`;
    }).join('')}</div>
  </section>`;
}

function revealLandingTrainers(){
  const section=view.querySelector('.tempo-people');
  if(!section || !('IntersectionObserver' in window) || matchMedia('(prefers-reduced-motion: reduce)').matches || document.documentElement.hasAttribute('data-limit-motion'))return;
  section.dataset.reveal='waiting';
  const observer=new IntersectionObserver(entries=>{
    if(entries.some(entry=>entry.isIntersecting)){section.dataset.reveal='visible';observer.disconnect()}
  },{threshold:.05});
  observer.observe(section.closest('.tempo-discovery')||section);
}

function landing() {
  const athlete=state.user?.role==='athlete';
  const searchURL=athlete?'/account#search':'#search';
  const android=true;
  const arrow='<svg aria-hidden="true" width="22" height="22" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M4 12h16m-7-7 7 7-7 7"/></svg>';
  return `<div class="svoy-public-main"><div class="tempo-home">
<div class="tempo-discovery">${finder()}${landingTrainerShowcase()}</div>
<section id="sports" aria-labelledby="sports-title">
<div class="tempo-head"><h2 id="sports-title">Выбери свой спорт</h2><a href="${searchURL}">Все виды спорта ${arrow}</a></div>
<div class="tempo-sports">${['Бокс','Плавание','Каратэ','Борьба','Фитнес','Теннис'].map((sport,i)=>
  `<a href="/account${catalogHash(sport)}" data-sport="${sport}"><span style="--x:${i%2*100}%;--y:${Math.floor(i/2)*50}%"></span><strong>${sport}</strong>${arrow}</a>`).join('')}</div>
</section>
<section class="tempo-route" id="how" aria-labelledby="how-title">
<div><h2 id="how-title">Как найти <br>своего тренера</h2><a href="${searchURL}">Начать подбор ${arrow}</a></div>
<ol>
<li><h3>Найди тренера</h3><p>Введи вид спорта, станцию метро или имя. Можно сразу посмотреть всех тренеров.</p></li>
<li><h3>Сравни тренеров</h3><p>Посмотри опыт, специализацию и стоимость занятия в каждой анкете.</p></li>
<li><h3>Запишись на занятие</h3><p>Открой анкету, нажми «Записаться» и выбери время. Проверь итоговую цену и отправь заявку.</p></li>
</ol></section>
<div class="tempo-pair">
${android?`<section id="android"><h2>Свой темп<br>на Android</h2><p>Переписка, заявки и расписание тренировок в одном приложении.</p><a class="tempo-action" href="/app-updates/athlete-215.apk" data-release="athlete" download>Скачать APK · 1.48.7 <svg width="20" height="20" aria-hidden="true" fill="none" stroke="currentColor" stroke-width="2" viewBox="0 0 24 24"><path d="M12 3v13m-6-6 6 6 6-6M4 17v4h16v-4"/></svg></a><small data-release-info>Для спортсменов · Сборка 215 · Android 8.0+ </small></section>`:''}
<section class="tempo-coaches"><h2>Ты тренер?</h2><p>Создай анкету и получай заявки от спортсменов в своём районе.</p><a class="tempo-action" href="https://coach.svtp.duckdns.org/">Для тренеров ${arrow}</a></section>
</div>
<section id="faq" aria-labelledby="faq-title"><h2 id="faq-title">Частые вопросы</h2><div>
<details><summary>Можно посмотреть анкеты без регистрации?</summary><p>Да, поиск и просмотр анкет открыты всем. Для переписки с тренером понадобится аккаунт.</p></details>
<details><summary>Как считается расстояние?</summary><p>По прямой между выбранной станцией и станцией тренера. Уточни адрес в чате, чтобы рассчитать время в пути.</p></details>
<details><summary>Как узнать полную стоимость тренировки?</summary><p>В анкете указана цена занятия. Спроси тренера, входят ли в неё посещение зала и аренда инвентаря.</p></details>
<details><summary>Как разместить анкету тренера?</summary><p>Зарегистрируйся в <a href="https://coach.svtp.duckdns.org/">кабинете тренера</a>, заполни анкету и отправь её на проверку. После одобрения она появится в поиске.</p></details>
</div></section>
<footer><a href="/">Свой темп</a><a href="#sports">Виды спорта</a><a href="#trail">Путь недели</a><a href="#how">Как это работает</a><a href="https://coach.svtp.duckdns.org/">Тренерам</a>${android?'<a href="#android">Android</a>':''}</footer>
</div></div>`;
}
const backIcon='<svg class="back-icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="m14 6-6 6 6 6"/></svg>';
const reducedMotion = window.matchMedia('(prefers-reduced-motion: reduce)');
let screenTransition;
function animateScreen(element, direction=0) {
  screenTransition?.cancel();
  if (limitMotion || reducedMotion.matches || !element.animate ||
      element.querySelector(".game-stage,.chat-panel,.search-list-step,[data-map-reset]")) return;
  // Do not transform the scroll container. Fixed controls keep their normal viewport.
  const target=element===view && element.childElementCount===1 ? element.firstElementChild : element;
  screenTransition=target.animate([
    {opacity:.8,transform:direction?'translateX('+direction*16+'px)':'translateY(6px)'},
    {opacity:1,transform:'none'}
  ],{duration:direction?255:210,easing:'cubic-bezier(.2,.65,.25,1)'});
}
function tabIndexFor(hash){
  return ['home','activity','chats','profile','settings'].indexOf(hash.slice(1)||'home');
}
function easeTabChange(event){
  const before=tabIndexFor(new URL(event.oldURL).hash);
  const after=tabIndexFor(location.hash);
  animateScreen(view,accountWorkspace && !adminSite && Math.min(before,after)>=0 ? Math.sign(after-before) : 0);
}
function coachCertificateLinks(coach,limit=3) {
  const count=coach?.certificatePhotoCount??(coach?.hasCertificate?1:0);
  return Array.from({length:Math.min(count,limit)},(_,index)=>{
    const href=`/certificate/${encodeURIComponent(coach.id)}/${index}`;
    return `<a class="certificate-link" href="${href}" target="_blank" rel="noopener"><img src="${href}" alt="Документ ${index+1}" loading="lazy"><span>Открыть документ ${index+1} ↗</span></a>`;
  }).join('');
}
function coachResumeDetails(coach,actions="") {
  return `<div class="trainer-facts"><span>${coach.place?'м. '+esc(metroText(coach)):'Место не указано'}</span><strong>${esc(trainerRate(coach))}</strong></div>
    ${actions}<dl>
    ${coach.specialty?`<dt>Специализация</dt><dd>${esc(coach.specialty)}</dd>`:''}
    ${coach.skills?`<dt>Что тренер умеет</dt><dd>${esc(coach.skills)}</dd>`:''}
    ${coach.experience?`<dt>Опыт</dt><dd>${esc(coach.experience)}</dd>`:''}
    ${Number.isInteger(coach.years)?`<dt>Стаж, лет</dt><dd>${coach.years}</dd>`:''}
    ${coach.workHistory?`<dt>Места работы и обучение</dt><dd>${esc(coach.workHistory)}</dd>`:''}
    ${coach.certificates||coach.hasCertificate?`<dt>Грамоты и сертификаты</dt><dd>${esc(coach.certificates||'')}
      ${coach.hasCertificate?`<div class="trainer-certificates">${coachCertificateLinks(coach)}</div>`:''}</dd>`:''}
    </dl>`;
}
function lessonActions(v){
 const coach=state.user.role==='coach';
 if(v.finished)return v.rated?'Отзыв опубликован':coach?'Тренировка завершена':`Тренировка завершена<button type="button" class="primary" data-rating="${esc(v.id)}">Оценить тренера</button>`;
 const end=new Date(v.endAt).toLocaleTimeString('ru-RU',{timeZone:'Europe/Moscow',hour:'2-digit',minute:'2-digit'});
 return `Идёт тренировка · до ${end} МСК${coach?`<button type="button" data-finish-lesson="${esc(v.id)}">Завершить тренировку</button>`:''}`;
}
async function loadFeedback(host,id){
 if(!host||!id)return;
 try{
  const {items,average}=await api('coach-reviews?id='+encodeURIComponent(id));
  host.innerHTML='<h2>Отзывы'+(items.length?' · ★ '+average.toFixed(1)+' из 5 ('+items.length+')':'')+'</h2>';
  if(!items.length){host.insertAdjacentHTML('beforeend','<p>Пока нет отзывов</p>');return}
  let index=0;
  const more=document.createElement('button');more.type='button';more.textContent='Ещё отзывы';
  function draw(){
   more.remove();
   for(const r of items.slice(index,index+5)){
    const stars=Math.max(0,Math.min(5,Math.floor(Number(r.stars)||0)));
    host.insertAdjacentHTML('beforeend',`<section><strong aria-label="${stars} из 5">${'★'.repeat(stars)}${'☆'.repeat(5-stars)}</strong> · ${new Date(r.at).toLocaleDateString('ru-RU')}<p>${esc(r.text)}</p></section>`);
   }
   index+=5;if(index<items.length)host.append(more);
  }
  more.onclick=draw;draw();
 }catch{host.textContent='Не удалось загрузить отзывы'}
}
document.addEventListener('click',event=>{
  const preview=event.target.closest('[data-show-training-qr]');
  if(!preview)return;
  const surface=preview.closest('[data-chat-peer]');
  const dialog=document.createElement('dialog');
  dialog.className='training-qr-dialog';
  dialog.dataset.trainingQr=preview.dataset.showTrainingQr;
  dialog.setAttribute('aria-label','QR-код тренировки');
  const code=preview.querySelector('img').cloneNode();
  code.alt='QR-код тренировки';
  const close=document.createElement('button');
  close.type='button';
  close.textContent='Закрыть';
  close.onclick=()=>dialog.close();
  dialog.append(code,close);
  surface.append(dialog);
  dialog.addEventListener('close',()=>dialog.remove(),{once:true});
  dialog.showModal();
});

document.addEventListener('click',async event=>{
 const action=event.target.closest('[data-rating],[data-finish-lesson]');
 if(!action)return;
 const surface=action.closest('[data-chat-peer]');
 const reload=async()=>{if(surface)await updateChat(surface);else{await refresh();render()}};
 if(action.dataset.finishLesson){
  if(!confirm('Завершить тренировку? Спортсмен сможет оставить отзыв.'))return;
  try{await api('lesson/finish',{id:action.dataset.finishLesson});await reload()}catch(error){alert(error.message)}
  return;
 }
 const dialog=document.createElement('dialog');
 dialog.className='rating-sheet';
 dialog.innerHTML=`<h2>Оцените тренера</h2><div class="score-stars">${[1,2,3,4,5].map(n=>`<button type="button" aria-label="${n} из 5">☆</button>`).join('')}</div>
 <textarea rows="4" maxlength="1000" aria-label="Отзыв" placeholder="Как прошла тренировка?"></textarea>
 <p>Оценка и текст появятся в анкете тренера без вашего имени.</p><p role="alert"></p>
 <button type="button" class="primary" disabled>Опубликовать</button> <button type="button">Отмена</button>`;
 document.body.append(dialog);dialog.showModal();dialog.onclose=()=>dialog.remove();
 let stars=0;
 const send=dialog.querySelector('.primary'),buttons=dialog.querySelectorAll('.score-stars button');
 buttons.forEach((b,i)=>b.onclick=()=>{
  stars=i+1;buttons.forEach((el,j)=>{el.textContent=j<stars?'★':'☆';el.setAttribute('aria-pressed',j===i)});
  send.disabled=false;
 });
 dialog.lastElementChild.onclick=()=>dialog.close();
 send.onclick=async()=>{
  send.disabled=true;
  try{
   await api('lesson/rate',{id:action.dataset.rating,stars,text:dialog.querySelector('textarea').value});
   dialog.close();await reload();
  }catch(e){dialog.querySelector('[role=alert]').textContent=e.message;send.disabled=false}
 };
});
function bookingOrigin(from, index) {
  if(from==='catalog')return '/catalog/'+(Number(index)||1);
  return ['finder','map','favorites','search','draft','landing'].includes(from)?'/'+from:'';
}
function trainerPage(id, from, sourceId, sourceTab) {
  const coach = coachApp && state.ownCoach?.id===id ? state.ownCoach : state.coaches.find(item=>item.id===id) || examples().find(item=>item.id===id);
  if (!coach) return '<article><h1>Тренер не найден</h1><a class="button" href="#trainers">К списку тренеров</a></article>';
  const ownProfile = coachApp && state.user?.id===id;
  const photo = coach.hasPhoto ? '/photo/'+encodeURIComponent(coach.id) : coach.samplePhoto;
  const destination = state.user?.role==='athlete' ? '#book/'
    : state.account ? '#settings/' : '/auth/start?coach=';
  const back = from==='finder'?(state.user?'#home':'/'):from==='favorites'?'#profile/favorites':from==='map' ? '#home/map' : from==='draft' ? '#new-request/trainers' : from==='request' && sourceId ? '#request/'+encodeURIComponent(sourceId)+(sourceTab==='trainers'?'/trainers':'/offers') : from==='catalog' ? catalogHash(catalogFilters['catalog-query']||'',Number(sourceId)||1) : from==='landing' ? '#search' : from==='search' ? '#search/results' : state.user?.role==='athlete' ? '#search' : state.account ? '#cabinet' : '#trainers';
  return `${ownProfile?`<div class="coach-profile-heading"><div><h2>Моя анкета</h2><p class="muted">Так её видят спортсмены.</p></div><a class="button primary" href="#edit-profile">Редактировать</a></div>`:`<a class="button page-back" href="${back}">${backIcon} ${from==="map"?"К карте":"Назад"}</a>`}<article class="trainer-profile">
    ${coach.samplePhoto?`<div class="trainer-portrait winter-portrait">${samplePortrait(photo)}</div>`:photo?`<img class="trainer-portrait" src="${esc(photo)}" alt="Фото профиля">`:''}
    <div><span class="tag">${esc(coach.sport)}</span>${favoriteButton(coach)}<h1>${esc(coach.name)}</h1>
    ${coach.samplePhoto?'<p class="muted">Демо-анкета · запись и чат недоступны</p>':coach.lastSeen?`<p class="muted">${presenceLabel(coach.lastSeen)}</p>`:''}
    ${coachResumeDetails(coach,coach.samplePhoto||ownProfile||state.account?.ownCoachId===coach.id?'':`<div class="location-tools trainer-actions"><a class="button primary" href="${destination}${encodeURIComponent(coach.id)}${destination==="#book/"?bookingOrigin(from,sourceId):""}">Записаться</a>
      ${coach.samplePhoto?'':`<a class="button" href="${state.user?.role==='athlete'?accountHref('chat/'):'/auth/start?chat=1&amp;coach='}${encodeURIComponent(coach.id)}">Написать в чат</a>`}</div>`)}
    ${!coach.samplePhoto&&!state.account&&!state.user?'<p class="muted">После входа или регистрации вы вернётесь к записи.</p>':''}</div></article>`;
}
/* Lucide scan-face and images icons. https://lucide.dev/license
ISC License

Copyright (c) 2026 Lucide Icons and Contributors

Permission to use, copy, modify, and/or distribute this software for any
purpose with or without fee is hereby granted, provided that the above
copyright notice and this permission notice appear in all copies.

THE SOFTWARE IS PROVIDED "AS IS" AND THE AUTHOR DISCLAIMS ALL WARRANTIES
WITH REGARD TO THIS SOFTWARE INCLUDING ALL IMPLIED WARRANTIES OF
MERCHANTABILITY AND FITNESS. IN NO EVENT SHALL THE AUTHOR BE LIABLE FOR
ANY SPECIAL, DIRECT, INDIRECT, OR CONSEQUENTIAL DAMAGES OR ANY DAMAGES
WHATSOEVER RESULTING FROM LOSS OF USE, DATA OR PROFITS, WHETHER IN AN
ACTION OF CONTRACT, NEGLIGENCE OR OTHER TORTIOUS ACTION, ARISING OUT OF
OR IN CONNECTION WITH THE USE OR PERFORMANCE OF THIS SOFTWARE.
*/
const supportsCamera=()=>typeof navigator.mediaDevices?.getUserMedia==='function';
function athleteAvatar(hasPhoto) {
  const user=state.user;
  const title=[user.firstName,user.lastName].filter(Boolean).join(' ')||user.name||'Мой профиль';
  const initials=title.trim().split(/\s+/).slice(0,2).map(part=>part.charAt(0)).join('').toLocaleUpperCase('ru');
  return `<div class="athlete-avatar-edit">
    ${hasPhoto?'<img src="/api/athlete/photo" alt="Фото профиля">':`<span class="member-initials" aria-hidden="true">${esc(initials)}</span>`}
    <button type="button" class="athlete-avatar-plus" data-avatar-options aria-haspopup="dialog" aria-label="Выбрать фото профиля"><svg aria-hidden="true" width="21" height="21" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linejoin="round"><path d="M3 6.5h4L9 4h6l2 2.5h4a1 1 0 0 1 1 1V19a1 1 0 0 1-1 1H3a1 1 0 0 1-1-1V7.5a1 1 0 0 1 1-1Z"/><circle cx="12" cy="13" r="4"/></svg></button>
  </div>
  <div class="member-name"><span>Спортсмен${user.profileNumber!=null?' · ID '+esc(user.profileNumber):''}</span><h2>${esc(title)}</h2><button type="button" class="photo-link" data-avatar-options aria-haspopup="dialog">${hasPhoto?'Изменить':'Добавить'} фото</button></div>
  <dialog class="photo-picker" aria-labelledby="photo-title">
    <header><h2 id="photo-title">Фото профиля</h2><button type="button" data-photo-close aria-label="Закрыть">×</button></header>
    <div class="photo-preview">${hasPhoto?'<img src="/api/athlete/photo" alt="Текущее фото">':'<span>'+esc(initials)+'</span>'}</div>
    <p role="status">JPG, PNG или WebP до 10 МБ</p>
    <button type="button" class="primary" data-photo-save hidden>Сохранить фото</button>
    <div class="avatar-source-actions">
    <button type="button" data-avatar-gallery><span class="avatar-source-circle"><svg aria-hidden="true" focusable="false" xmlns="http://www.w3.org/2000/svg" width="24" height="24" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" > <path d="m22 11-1.296-1.296a2.4 2.4 0 0 0-3.408 0L11 16" /> <path d="M4 8a2 2 0 0 0-2 2v10a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2" /> <circle cx="13" cy="7" r="1" fill="currentColor" /> <rect x="8" y="2" width="14" height="14" rx="2" /> </svg></span><span>Выбрать файл</span></button>
    ${supportsCamera()?`<button type="button" data-avatar-camera><span class="avatar-source-circle"><svg aria-hidden="true" focusable="false" xmlns="http://www.w3.org/2000/svg" width="24" height="24" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" > <path d="M3 7V5a2 2 0 0 1 2-2h2" /> <path d="M17 3h2a2 2 0 0 1 2 2v2" /> <path d="M21 17v2a2 2 0 0 1-2 2h-2" /> <path d="M7 21H5a2 2 0 0 1-2-2v-2" /> <path d="M8 14s1.5 2 4 2 4-2 4-2" /> <path d="M9 9h.01" /> <path d="M15 9h.01" /> </svg></span><span>Сделать фото</span></button>`:''}
  ${hasPhoto?'<button type="button" class="athlete-avatar-remove" data-remove-athlete-photo>Удалить фото</button>':''}
  </div>
  </dialog>
  <input id="athlete-photo" type="file" accept="image/jpeg,image/png,image/webp" hidden>
`;
}
function profileActions() {
  return `<section class="profile-account-actions"><h2>Управление аккаунтом</h2>
    <div class="profile-session-actions"><button type="button" data-logout>Выйти из аккаунта</button></div>
    <div class="profile-danger-actions"><a class="button" href="${accountHref('chat/support/delete-account')}">Запросить удаление аккаунта</a></div>
    <p class="muted">Запрос на удаление откроет чат с поддержкой.</p></section>`;
}

function cameraDialog(){return `   <p class="muted" data-athlete-photo-status role="status"></p>
   <dialog class="avatar-camera-dialog" aria-label="Фото профиля"><h2>Фото профиля</h2><div class="camera-view"><video autoplay muted playsinline></video><span class="camera-guide" aria-hidden="true"></span></div>
   <p data-camera-status role="status"></p><div class="camera-controls">
   <button type="button" data-camera-cancel>Отмена</button><button type="button" class="primary camera-shutter" aria-label="Сделать фото" data-camera-capture data-athlete-capture disabled></button></div></dialog>
`}
function registrationGuide(tip){
  return '<p class="registration-guide" role="status"><strong>Рико</strong> '+esc(tip)+'</p>';
}
function athleteProfile() {
  const {name,firstName,lastName,patronymic,hasAthletePhoto,preferredMetro,preferredMetroLine}=state.user;
  const [given='',...family]=name.trim().split(/\s+/);
  return `<article class="tempo-profile athlete-profile-sheet">
   ${state.user.needsAthleteProfile?'<h1>Заполните профиль</h1>'+registrationGuide('Сначала проверьте имя и фамилию. Затем выберите удобное метро и нажмите «Сохранить профиль».'):profileHead('Редактировать профиль')}
   <section class="profile-person"><div class="athlete-avatar-tools">${athleteAvatar(hasAthletePhoto)}</div>${cameraDialog()}</section>
   <form data-form="athlete" class="profile-group"><h2>Личные данные</h2><div class="athlete-names">
   <label>Фамилия<input name="lastName" autocomplete="family-name" maxlength="60" required value="${esc(lastName || family.join(' '))}"></label>
   <label>Имя<input name="firstName" autocomplete="given-name" maxlength="60" required value="${esc(firstName || given)}"></label>
   <label>Отчество<input name="patronymic" autocomplete="additional-name" maxlength="60" value="${esc(patronymic || '')}"></label></div>
   ${state.athleteBirthDateSupported?`<label>Дата рождения<input type="date" name="birthDate" min="1900-01-01" max="${new Date().toLocaleDateString('sv-SE',{timeZone:'Europe/Moscow'})}" autocomplete="bday" ${state.user.birthDate?'required':''} value="${esc(state.user.birthDate||'')}"></label>`:''}
   <h2>О тренировках</h2>
   <label>Цель тренировок<textarea name="goal" maxlength="240" rows="2" placeholder="Например, пробежать первые 5 км">${esc(state.user.goal||'')}</textarea></label>
   <label>Уровень подготовки<textarea name="preparation" maxlength="400" rows="2" placeholder="Например, занимаюсь полгода">${esc(state.user.preparation||'')}</textarea></label>
   ${metroField(state.user,'preferredMetro','Метро для тренировок')}
   <div class="profile-save-row"><button type="button" data-revert-profile hidden>Отменить изменения</button><button type="submit" class="primary">Сохранить профиль</button></div></form></article>`;
}
function updateProfileActions(form) {
  const changed=Array.from(form.elements).some(field=>field.name && field.value!==field.dataset.original);
  form.querySelector('[data-revert-profile]').hidden=!changed;
}
function watchProfile(){
  const form=view.querySelector('form[data-form="athlete"]');
  if(!form)return;
  const fields=Array.from(form.elements).filter(field=>field.name);
  fields.forEach(field=>field.dataset.original=field.value);
  const label=form.querySelector('[data-athlete-metro-label]');
  const original=label.textContent;
  form.addEventListener('input',()=>updateProfileActions(form));
  form.querySelector('[data-revert-profile]').onclick=()=>{
    fields.forEach(field=>field.value=field.dataset.original);
    label.textContent=original;
    updateProfileActions(form);
    fields[0]?.focus();
  };
}
async function previewAvatar(input,file) {
  const dialog=input.closest('.athlete-avatar-tools').querySelector('.photo-picker');
  const message=dialog.querySelector('p');
  const save=dialog.querySelector('[data-photo-save]');
  const choices=dialog.querySelector('.avatar-source-actions');
  choices.inert=true;
  save.disabled=true;
  message.textContent='Готовим фото…';
  try {
    const photo=await encodePhoto(file);
    if(!dialog.open)return;
    const image=new Image();
    image.alt='Предпросмотр фото';
    image.src='data:image/'+(photo.startsWith('/9j/')?'jpeg':'webp')+';base64,'+photo;
    dialog.querySelector('.photo-preview').replaceChildren(image);
    dialog.photo=photo;
    message.textContent='Так фото будет выглядеть в профиле';
    save.hidden=false;
    dialog.querySelector('[data-avatar-gallery] span:last-child').textContent='Выбрать другое';
    dialog.querySelector('[data-remove-athlete-photo]')?.setAttribute('hidden','');
  } catch(error) { message.textContent=error.message; }
  finally { choices.inert=false; save.disabled=false; }
}
async function saveAthleteAvatar(control, file, portrait) {
  const sheet=control.closest('.athlete-profile-sheet');
  const status=sheet.querySelector('[data-athlete-photo-status]');
  const tools=sheet.querySelector('.athlete-avatar-tools');
  if (tools.hasAttribute('inert')) return;
  tools.inert=true;
  status.textContent='Сохраняем фото…';
  try {
    await api('athlete/photo',{photo:portrait||(file?await encodePhoto(file):'')});
    state.user.hasAthletePhoto=!!(file||portrait);
    tools.innerHTML=athleteAvatar(state.user.hasAthletePhoto);
    tools.querySelector('[data-avatar-options]').focus({preventScroll:true});
    status.textContent=state.user.hasAthletePhoto?'Фото обновлено.':'Фото удалено.';
  } catch(error) {
    status.textContent=error.message;
    if (file) control.value='';
  } finally { tools.inert=false; }
}
function chooseRole(coachId) {
  const role=coachApp?'coach':'athlete';
  const has = state.account.roles.includes(role);
  const trainer = state.coaches.find(item=>item.id===coachId);
  return `<section class="hero"><h1>${coachApp?'Кабинет тренера':'Профиль спортсмена'}</h1>
    <p>${coachApp?'Оформите анкету и откликайтесь на заявки.':trainer?`Продолжите запись к тренеру ${esc(trainer.name)}.`:'Настройте профиль, чтобы отправлять заявки и записываться.'}</p>
    <button class="primary" data-choose-role="${role}">${has?'Открыть кабинет':coachApp?'Заполнить анкету':'Создать профиль'}</button></section>`;
}
function coachHome() {
  const arrow='<svg aria-hidden="true" width="22" height="22" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M4 12h16m-7-7 7 7-7 7"/></svg>';
  return `<div class="tempo-home trainer-home">
<section class="tempo-cover" aria-labelledby="trainer-title">
<img src="/coach-landing-session.webp" width="840" height="560" fetchpriority="high" alt="">
<div class="tempo-intro">
<span class="tempo-city"><svg aria-hidden="true" width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><path d="M20 10c0 5-8 12-8 12S4 15 4 10a8 8 0 1 1 16 0Z"/><circle cx="12" cy="10" r="3"/></svg>Для тренеров Москвы</span>
<h1 id="trainer-title">Находите учеников.<br><em>Ведите занятия.</em></h1>
<p>Разместите анкету, получайте заявки рядом с вашим залом и согласовывайте занятия в чате.</p>
<div class="trainer-cta"><a class="tempo-action" href="/auth/start?mode=register">Создать анкету ${arrow}</a><a href="/auth/start">Войти в кабинет</a></div>
</div></section>
<section id="tools" class="office-tour">
<div><h2>Как устроен кабинет</h2>
<p>Выберите раздел, чтобы посмотреть пример.</p>
<div class="tour-options" role="group" aria-label="Пример кабинета">
<button type="button" aria-pressed="true" data-tour="agenda">Расписание</button>
<button type="button" aria-pressed="false" data-tour="inbox">Заявки</button>
<button type="button" aria-pressed="false" data-tour="stats">Статистика</button>
</div></div>
<div class="tour-frame" aria-live="polite">
<div data-example="agenda"><small>Пример расписания</small><h3>Среда, 16 декабря</h3>
<div class="tour-row"><b>09:00</b><span>Анна · Бокс</span><strong>Подтверждено</strong></div>
<div class="tour-row"><b>14:30</b><span>Илья · ОФП</span><strong>Ждём ответа</strong></div>
<div class="tour-row"><b>19:30</b><span>Мария · Бокс</span><strong>Подтверждено</strong></div>
</div>
<div data-example="inbox" hidden><small>Пример заявки</small><h3>Первое занятие с Марией</h3>
<p>«Хочу попробовать бокс. Можно в среду после работы?»</p>
<div class="tour-row"><b>19:30</b><span>м. Сокол</span><strong>2 500 ₽</strong></div>
<p>Предложите время и цену в чате. После подтверждения занятие появится в расписании.</p></div>
<div data-example="stats" hidden><small>Пример за неделю</small><h3>42 просмотра анкеты</h3>
<div class="tour-bars">${[4,7,5,9,6,8,3].map((n,i)=>`<span><b>${n}</b><i style="height:${n*11}px"></i>${['Пн','Вт','Ср','Чт','Пт','Сб','Вс'][i]}</span>`).join('')}</div>
<p>В кабинете можно сравнить просмотры и занятия по дням.</p></div>
</div></section>
<section class="tempo-route" id="how"><div><h2>От анкеты <br>до первой заявки</h2><a href="/auth/start?mode=register">Создать анкету ${arrow}</a></div>
<ol><li><h3>Заполните анкету</h3><p>Добавьте фото, специализацию, цену за час и ближайшую станцию метро.</p></li>
<li><h3>Отправьте на проверку</h3><p>Статус появится в кабинете. После одобрения спортсмены увидят анкету в поиске.</p></li>
<li><h3>Подтвердите тренировку</h3><p>Обсудите детали в чате. Подтверждённое занятие появится в расписании.</p></li></ol></section>
<section class="trainer-guide">
<div><h2>Что написать<br>в анкете</h2><p>Расскажите, с кем вы работаете и как проходит первое занятие. Новичку важно знать, нужна ли подготовка и что взять с собой.</p><p>Укажите ближайшее метро и цену за час. Если вход в зал оплачивается отдельно, напишите об этом сразу.</p></div>
<div class="guide-example"><small>Пример анкеты</small><h3>Бокс для начинающих</h3><p>На первой тренировке разомнёмся, разберём стойку и попробуем первые удары на лапах. Спаррингов не будет.</p><p>Возьмите сменную обувь и воду. Перчатки дам на месте.</p><p class="guide-price">м. Сокол · 2 500 ₽ за 60 минут<br>Вход в зал включён</p></div>
</section>
<section class="trainer-guide">
<div class="guide-example guide-chat"><small>Пример переписки</small><p>Можно в среду после работы, в 18:00?</p><p>В 18:00 у меня занятие. Подойдёт среда в 19:30? Встретимся у стойки клуба.</p><p>Да, спасибо! Подтверждаю.</p></div>
<div><h2>Если время<br>не подходит</h2><p>Предложите другое время в чате. Спортсмен увидит новую дату и сможет подтвердить её в карточке тренировки.</p><p>Перед выходом проверьте статус занятия в расписании. В переписке удобно оставить адрес, этаж и ориентир у входа.</p></div>
</section>
<div class="tempo-pair">
<section id="mobile-office"><h2>Кабинет<br>в телефоне</h2><p>Отвечайте на заявки и сверяйтесь с расписанием в приложении «Тренерская».</p><a class="tempo-action" href="/app-updates/coach-174.apk" data-release="coach" download>Скачать APK ${arrow}</a><small data-release-info>Android 8.0 и новее</small></section>
<section class="tempo-coaches"><h2>Ищете тренера?</h2><p>Выберите спорт и станцию метро, чтобы найти занятия рядом с домом или работой.</p><a class="tempo-action" href="https://svtp.duckdns.org/">Спортсменам ${arrow}</a></section></div>
<section id="faq"><h2>Частые вопросы</h2><div>
<details><summary>Как спортсмены найдут мою анкету?</summary><p>После проверки анкета появится в поиске по виду спорта и станции метро.</p></details>
<details><summary>Кто определяет цену занятия?</summary><p>Вы указываете стоимость 60 минут в анкете. Для отдельной тренировки можно предложить другую цену.</p></details>
<details><summary>Как изменить опубликованную анкету?</summary><p>В профиле выберите «Редактировать анкету», внесите изменения и отправьте анкету на проверку.</p></details>
<details><summary>Можно приложить сертификаты и грамоты?</summary><p>Да. Загрузите фотографии документов при заполнении анкеты. Убедитесь, что текст хорошо читается.</p></details>
<details><summary>Можно проводить занятия с выездом?</summary><p>Да. Укажите в анкете радиус, в пределах которого готовы выезжать.</p></details>
<details><summary>Как войти в кабинет?</summary><p>На <a href="/auth/start">странице входа</a> выберите Google или запросите код на подтверждённую почту.</p></details>
</div></section>
<footer><a href="/">Тренерская</a><a href="/auth/start">Войти</a><a href="/auth/start?mode=register">Регистрация</a><a href="https://svtp.duckdns.org/">Спортсменам</a></footer></div>`;
}
let stationDirectory=new Set();
const stopId=(name,line)=>JSON.stringify([name,line]);
const metroNames=item=>item?.metroStops?.length ? [...new Set(item.metroStops.map(stop=>stop.name))] :
  [item?.preferredMetro||item?.metro||metroFor(item||{})].filter(Boolean);
const metroText=item=>metroNames(item).join(', ');
function savedStops(item){
  if(item?.metroStops?.length)return item.metroStops;
  const name=metroNames(item)[0],line=item?.stationLine||item?.preferredMetroLine;
  if(!name)return [];
  const station=metroStations.find(s=>s[0]===name && (!line || s[3]===line));
  return [{name,line:station?.[3]||line||''}];
}
function stopSummary(stops){
  return stops.map(({name,line})=>name+(metroLineNumbers[line]?' · '+metroLineNumbers[line]:'')).join('  ·  ')||'Выбрать станции';
}
function metroField(item,field,title){
  const stops=savedStops(item);
  const line=field==='place'?'stationLine':field==='preferredMetro'?'preferredMetroLine':'';
  return `<div class="stops-field">
    <button type="button" aria-haspopup="dialog" data-stops="${field}"><strong>${title}</strong>
    <span data-athlete-metro-label>${esc(stopSummary(stops))}</span>${profileIcons.next}</button>
    <input type="hidden" name="metroStops" value="${esc(JSON.stringify(stops))}" data-initial-value="${esc(JSON.stringify(stops))}">
    <input type="hidden" name="${field}" value="${esc(stops[0]?.name||'')}">
    ${line?`<input type="hidden" name="${line}" value="${esc(stops[0]?.line||'')}">`:''}</div>`;
}
function nearbyStations(origin){
  const lines=new Set();
  return metroStations.map((station,index)=>({station,index,km:distance(station.slice(1,3),origin)}))
    .filter(({km,station:s})=>km<=2 && stationDirectory.has(stopId(s[0],s[3])))
    .sort((a,b)=>a.km-b.km)
    .map(hit=>{
      const first=!lines.has(hit.station[3]);
      lines.add(hit.station[3]);
      return {...hit,first};
    });
}
function openStops(trigger){
  const kind=trigger.dataset.stops, single=kind==='area', catalog=kind==='catalog';
  const fields=trigger.form?.elements;
  const initial=single?[]:catalog?catalogStops:JSON.parse(fields.metroStops.value);
  const selected=new Map(initial.map(s=>[stopId(s.name,s.line),s]));
  const dialog=document.createElement('dialog');
  dialog.id='station-sheet';
  dialog.setAttribute('aria-labelledby','stop-title');
  dialog.innerHTML=`<div class="st-head"><h2 id="stop-title">${single?'Центр поиска':'Удобные станции'}</h2><button type="button" data-dismiss aria-label="Закрыть">${menuIcons.x}</button></div>
    <div class="st-actions"><button type="button" data-near></button>
    <button type="button" data-scheme>${profileIcon('M3 5l6-3 6 3 6-3v17l-6 3-6-3-6 3zM9 2v17M15 5v17')}Схема</button></div>
    <div class="st-chips"></div>
    <small role="status">${single?'Выбери одну станцию для расчёта радиуса.':kind==='place'?'Можно выбрать несколько. Первая станция будет основной.':'Отметь одну или несколько станций на любых линиях.'}</small>
    <input type="search" placeholder="Название станции или линии" aria-label="Поиск станции или линии" autocomplete="off">
    <div class="st-list"></div>
    <button type="button" data-apply></button>`;
  document.body.append(dialog);
  const q=selector=>dialog.querySelector(selector);
  const list=q('.st-list'), chips=q('.st-chips'), search=q('input'), status=q('[role=status]'), near=q('[data-near]'), apply=q('[data-apply]');
  let nearby=null;
  function setNearIcon(all){
    near.innerHTML=all?profileIcon('M4 6h1m4 0h11M4 12h1m4 0h11M4 18h1m4 0h11')+'Все станции Москвы':
      profileIcon('M20 10c0 5-8 12-8 12S4 15 4 10a8 8 0 1 1 16 0M15 10a3 3 0 1 1-6 0 3 3 0 1 1 6 0')+'Найти рядом · 2 км';
  }
  setNearIcon(false);
  q('[data-scheme]').onclick=()=>{
    const frame=document.createElement('iframe');
    frame.title='Выбор по схеме метро';
    frame.src='/metro-map.html#selected='+encodeURIComponent(JSON.stringify([...selected.values()].map(s=>[s.name,s.line])));
    const receive=event=>{
      if(event.origin!==location.origin||event.source!==frame.contentWindow||event.data?.kind!=='metro')return;
      const {name,line}=event.data,id=stopId(name,line);
      if(stationDirectory.has(id)){
        if(selected.has(id))selected.delete(id);
        else {if(single)selected.clear();selected.set(id,{name,line});}
        search.value='';reset('Можно добавить ещё станцию или подтвердить выбор.');
      }
      cleanup();q('[data-scheme]').focus();
    };
    function cleanup(){frame.remove();window.removeEventListener('message',receive);dialog.removeEventListener('close',cleanup);}
    dialog.addEventListener('close',cleanup);
    window.addEventListener('message',receive);
    dialog.append(frame);frame.focus();
  };
  function refreshSelection(){
    chips.innerHTML=Array.from(selected.values(),(s,i)=>`<button type="button" data-remove="${i}" aria-label="Убрать ${esc(s.name+' '+s.line)}">${esc(s.name)} · ${esc(metroLineNumbers[s.line]||s.line)} ×</button>`).join('');
    apply.disabled=!selected.size && !catalog && kind!=='preferredMetro';
    apply.textContent=selected.size?'Готово · '+selected.size:initial.length?'Сбросить выбор':'Готово';
    for(const button of list.querySelectorAll('[data-stop]')){
      const s=metroStations[button.dataset.stop];
      button.setAttribute('aria-pressed',String(selected.has(stopId(s[0],s[3]))));
    }
  }
  function show(){
    const candidates=matchingMetroStations(search.value).filter(({station:s})=>stationDirectory.has(stopId(s[0],s[3])));
    const allowed=new Set(candidates.map(hit=>hit.index));
    const hits=nearby?nearby.filter(hit=>allowed.has(hit.index)):candidates;
    const row=({station,index,km})=>metroOption(station,`data-stop="${index}"`).replace('</strong>',(km==null?'':` <em>${Math.round(km*1000)} м</em>`)+'</strong>');
    const pinned=hits.filter(h=>selected.has(stopId(h.station[0],h.station[3])));
    const rest=hits.filter(h=>!selected.has(stopId(h.station[0],h.station[3])));
    if(nearby && rest.length){
      const other=rest.filter(hit=>!hit.first);
      list.innerHTML=(rest.some(h=>h.first)?'<h3>Ближайшие на разных линиях</h3>':'')+rest.filter(h=>h.first).map(row).join('')+
        (other.length?'<h3>Ещё в радиусе 2 км</h3>'+other.map(row).join(''):'');
    }else list.innerHTML=hits.length?rest.map(row).join(''):'<p>Станции не найдены. Измените запрос.</p>';
    if(pinned.length)list.insertAdjacentHTML('afterbegin','<h3>Выбрано</h3>'+pinned.map(row).join(''));
    refreshSelection();
    list.scrollTop=0;
  }
  function reset(text){
    near.disabled=false;
    setNearIcon(false);
    nearby=null;
    status.textContent=text;
    show();
  }
  near.onclick=()=>{
    if(nearby)return reset('Можно выбрать станцию вручную или повторить поиск рядом.');
    if(!navigator.geolocation)return reset('Геолокация недоступна. Найди станцию по названию.');
    near.disabled=true;
    status.textContent='Определяем местоположение. Координаты останутся на устройстве.';
    navigator.geolocation.getCurrentPosition(({coords})=>{
      if(!dialog.open)return;
      if(coords.accuracy>2000)return reset('Слишком низкая точность. Уточни местоположение или выбери вручную.');
      nearby=nearbyStations([coords.latitude,coords.longitude]);
      if(!nearby.length)return reset('В радиусе 2 км станций нет. Выбери подходящие вручную.');
      search.value='';
      near.disabled=false;
      setNearIcon(true);
      status.textContent='До 2 км по прямой. Точность геолокации ±'+Math.ceil(coords.accuracy)+' м.';
      show();
    },err=>{
      if(dialog.open)reset((err.code===1?'Нет доступа к геолокации.':'Не удалось определить место.')+' Выбери станцию вручную.');
    },{enableHighAccuracy:true,timeout:12000,maximumAge:0});
  };
  search.oninput=show;
  dialog.onclick=event=>{
    event.stopPropagation();
    const btn=event.target.closest('button');
    if(!btn)return;
    const {stop,remove}=btn.dataset;
    if(remove!==undefined)selected.delete([...selected.keys()][Number(remove)]);
    else if(stop!==undefined){
      const [name,,,line]=metroStations[stop],id=stopId(name,line);
      if(selected.has(id))selected.delete(id);
      else {if(single)selected.clear();selected.set(id,{name,line});}
    }else return;
    show();
    if(remove!==undefined)search.focus();
    else chips.scrollTop=chips.scrollHeight;
  };
  q('[data-dismiss]').onclick=()=>dialog.close();
  apply.onclick=()=>{
    const stops=[...selected.values()], first=stops[0];
    if(!trigger.isConnected)return dialog.close();
    if(single){
      const index=metroStations.findIndex(s=>s[0]===first.name && s[3]===first.line);
      setSearchPoint(metroStations[index].slice(1,3),String(index));
      trigger.textContent=first.name+' · '+first.line;
    }else if(catalog){
      catalogStops=stops;
      document.querySelector('#catalog-metro').value='';
      updateCatalog(true);
    }else{
      fields.metroStops.value=JSON.stringify(stops);
      fields[kind].value=first?.name||'';
      const line=fields.stationLine||fields.preferredMetroLine;
      if(line)line.value=first?.line||'';
      trigger.querySelector('span').textContent=stopSummary(stops);
      if(kind==='preferredMetro')updateProfileActions(trigger.form);
      if(kind==='metro')Object.assign(requestDraft(),{metroStops:stops,metro:first.name});
    }
    dialog.close();
  };
  dialog.onclose=()=>dialog.remove();
  show();
  dialog.showModal();
}
document.addEventListener('click',event=>{
  const button=event.target.closest('[data-stops]');
  if(button)openStops(button);
});
function coachProfile() {
  const profile=state.ownCoach;
  const [firstName='',...lastNames] = state.user.name.trim().split(/\s+/);
  const required = state.user.needsCoachProfile;
  return `<article class="profile-sheet coach-onboarding"><h1>${required?'Заполните профиль тренера':'Анкета тренера'}</h1>
  <p class="muted">${required?'Заполните обязательные поля, чтобы работать с заявками.':'После сохранения отправим анкету на проверку.'}</p>
  <form data-form="coach" data-step="0" novalidate><div class="coach-progress"><span data-coach-position>Шаг 1 из 7</span><progress aria-label="Заполнение анкеты" max="7" value="1"></progress></div><section class="coach-step" data-coach-step><h2 tabindex="-1">Как вас зовут?</h2>${registrationGuide('Проверьте имя и фамилию. Нажмите «Далее», чтобы добавить портрет.')}
  <div class="grid"><label>Имя<input name="firstName" autocomplete="given-name" maxlength="60" data-russian-name required value="${esc(profile?.firstName||state.user.firstName||firstName)}"></label>
  <label>Фамилия<input name="lastName" autocomplete="family-name" maxlength="60" data-russian-name required value="${esc(profile?.lastName||state.user.lastName||lastNames.join(' '))}"></label></div>
  <p class="muted coach-field-hint">Укажите имя и фамилию русскими буквами.</p><label>Отчество<input name="patronymic" data-russian-name autocomplete="additional-name" maxlength="60" required placeholder="Если нет, поставьте —" value="${esc(profile ? profile.patronymic || '—' : state.user.patronymic || '')}"></label></section><section class="coach-step" data-coach-step hidden><h2 tabindex="-1">Добавьте фото</h2><div class="coach-photo-card" data-existing-photo="${!!profile?.hasPhoto}">
  <button type="button" class="avatar coach-camera-button" ${supportsCamera()?'data-open-camera aria-label="Открыть камеру"':'data-pick-photo aria-label="Выбрать фото"'}>
    <img id="photo-preview" ${profile?.hasPhoto?`src="/photo/${profile.id}"`:'hidden'} alt=""><span id="photo-placeholder" ${profile?.hasPhoto?'hidden':''} aria-hidden="true"><span class="portrait-smile"></span></span>
  </button>
  <div>${registrationGuide('Выберите портрет, на котором хорошо видно лицо.')}<p data-photo-status role="status">${profile?.hasPhoto?'Фото добавлено':'Добавьте фотографию профиля'}</p>
  <div class="coach-photo-actions">${supportsCamera()?'<button type="button" data-open-camera>Открыть камеру</button>':''}<button type="button" data-pick-photo>Загрузить из файлов</button></div>
  <input id="coach-photo" type="file" accept="image/jpeg,image/png,image/webp" hidden aria-hidden="true">
  <p class="muted">JPG, PNG или WebP до 10 МБ.</p></div>
  </div>
  <dialog class="coach-camera-dialog" aria-labelledby="camera-title">
    <h2 id="camera-title">Фото для анкеты</h2><p class="muted">Поместите лицо целиком в круг.</p>
    <div class="camera-view"><video autoplay muted playsinline></video><span class="camera-guide" aria-hidden="true"></span></div>
    <p data-camera-status role="status"></p><div class="camera-controls">
    <button type="button" data-camera-cancel>Отмена</button><button type="button" class="primary camera-shutter" aria-label="Сделать фото" data-camera-capture disabled></button></div>
  </dialog>
  </section><section class="coach-step" data-coach-step hidden><h2 tabindex="-1">Что вы преподаёте?</h2>${registrationGuide('Выберите вид спорта и укажите специализацию.')}${sportPicker('coach',profile?.sport||'')}
  <label>Специализация<input name="specialty" maxlength="80" required placeholder="Например, тренер по боксу для начинающих" value="${esc(profile?.specialty||'')}"></label>
  </section><section class="coach-step" data-coach-step hidden><h2 tabindex="-1">Ваши навыки</h2>${registrationGuide('Опишите, чему вы помогаете научиться.')}<label>Навыки<textarea name="skills" maxlength="600" rows="3" required placeholder="Например, постановка техники и подготовка к первому спаррингу">${esc(profile?.skills||'')}</textarea></label>
  </section><section class="coach-step" data-coach-step hidden><h2 tabindex="-1">Стаж и опыт</h2>${registrationGuide('Укажите стаж и расскажите, где вы работали.')}<div class="grid"><label>Стаж, лет<input name="years" type="number" min="0" max="80" required value="${profile?.years??''}"></label>
  <label>Где работали или учились<textarea name="workHistory" maxlength="600" rows="3" required placeholder="Клубы, секции, образование или самостоятельная практика">${esc(profile?.workHistory||'')}</textarea></label></div>
  <label>Опыт работы<textarea name="experience" maxlength="600" rows="4" placeholder="Например, сколько лет вы тренируете и с кем работаете">${esc(profile?.experience||'')}</textarea></label>
  </section><section class="coach-step" data-coach-step hidden><h2 tabindex="-1">Условия занятий</h2>${registrationGuide('Выберите метро, место занятий и цену.')}${metroField(profile,'place','Метро рядом с залом')}
  <label><input type="checkbox" name="groupTraining" ${profile?.groupTraining?'checked':''}> Провожу также групповые тренировки</label>
  <label>Цена за 60 минут, ₽<input type="number" name="price" min="0" max="100000" required value="${profile?.price??''}"></label>
  <label>Радиус выезда, км (0 — без выезда)<input type="number" name="travel" min="0" max="25" required value="${profile?.travel??0}"></label>
  </section><section class="coach-step" data-coach-step hidden><h2 tabindex="-1">Грамоты и сертификаты</h2>${registrationGuide('Добавьте документы и отправьте анкету на проверку.')}
  <p class="muted">Можно оставить этот шаг пустым и сохранить анкету.</p>
  <label>Название и год<textarea name="certificates" maxlength="400" rows="2">${esc(profile?.certificates||'')}</textarea></label>
  <input id="coach-certificate" name="certificate" type="file" accept="image/jpeg,image/png,image/webp" multiple hidden>
  <button type="button" data-pick-certificate>Выбрать фото грамот</button>
  <p class="muted" data-certificate-status role="status">До трёх фото. Если выберете новые фотографии, они заменят текущие.</p>
  ${profile?.hasCertificate?`<section class="admin-profile-section"><h3>Документы</h3><div class="trainer-certificates">${coachCertificateLinks(profile,20)}</div></section>`:''}
  </section><div class="coach-step-actions">${required?'':'<a class="button" href="#home">Отмена</a>'}<button type="button" data-coach-back hidden>Назад</button><button type="button" class="primary" data-coach-next>Далее</button><button type="submit" class="primary" data-coach-save hidden>${'Отправить на проверку'}</button></div></form></article>${phoneAppNotice()}`;
}
function setSearchPoint(point,station) {
  Object.assign(filter,{progress:1,center:point,station,located:false,confirmed:false,pendingSignIn:false});
  document.querySelectorAll('[data-metro-station]').forEach(button=>{
    button.setAttribute('aria-pressed',String(button.dataset.metroStation===station));
  });
  rememberArea();
  updateSearch();
}
function distance(point, origin = filter.center) {
  const radians = n => n * Math.PI / 180;
  const [a,b] = origin.map(radians);
  const [c,d] = point.map(radians);
  return 12742*Math.asin(Math.min(1,Math.sqrt(Math.sin((c-a)/2)**2 + Math.cos(a)*Math.cos(c)*Math.sin((d-b)/2)**2)));
}
function updateSearch() {
  const next=document.querySelector('[data-next-radius]');
  if (next) {next.disabled=!filter.center;next.textContent=filter.center?'Выбрать радиус →':'Далее';}
  const radius=document.querySelector('#radius-value');
  if (radius) {radius.textContent=filter.radius+' км';drawSearchRadius();}

}
function metroStationLabel([name,,,line]) {
  return line ? name+' · '+line : name;
}
const metroLineNumbers = {
  'МЦД-1':'D1','МЦД-2':'D2','МЦД-3':'D3','МЦД-4':'D4',
  'Сокольническая':'1', 'Замоскворецкая':'2', 'Арбатско-Покровская':'3',
  'Филевская':'4', 'Кольцевая':'5', 'Калужско-Рижская':'6',
  'Таганско-Краснопресненская':'7', 'Калининская':'8', 'Солнцевская':'8А',
  'Серпуховско-Тимирязевская':'9', 'Люблинско-Дмитровская':'10',
  'Большая кольцевая линия':'11', 'Бутовская':'12', 'МЦК':'14',
  'Некрасовская':'15', 'Троицкая':'16', 'Рублёво-Архангельская':'17',
};
function matchingMetroStations(query) {
  const words=searchText(query).match(/[\p{L}\p{N}]+/gu)||[];
  return metroStations.map((station,index)=>({station,index})).filter(({station})=>{
    const line=station[3]||'';
    const code=metroLineNumbers[line]||'';
    const aliases=code==='11'?'БКЛ BKL':code==='14'?'МЦК':'';
    const label=searchText([station[0],line,aliases,code,code.replace('D','Д'),station[0]==='Москва-Сити'?'Деловой центр Тестовская':''].join(' '));
    return words.every(word=>/^\d/.test(word)?(searchText(code)===word || (line.startsWith('МЦД') && words.includes('мцд') && code.slice(1)===word)):label.includes(word));
  });
}
function metroOption([name,,,line,color], attributes) {
  const safeColor=/^[0-9a-f]{6}$/i.test(color)?color:'555555';
  const code=metroLineNumbers[line]||'';
  const label=code==='11'?'БКЛ · '+line:code==='14'?'МЦК · Московское центральное кольцо':line;
  const [r,g,b]=safeColor.match(/../g).map(v=>parseInt(v,16)/255).map(v=>v<=.04045?v/12.92:((v+.055)/1.055)**2.4);
  const ink=.2126*r+.7152*g+.0722*b>.179?'#101010':'white';
  return `<button type="button" class="metro-option" ${attributes}>
    <span class="metro-line-badge" style="--metro-color:#${safeColor};--line-ink:${ink}" aria-hidden="true">${esc(code)}</span>
    <span class="metro-option-copy"><strong>${esc(name)}</strong>
      ${label?`<small>${esc(code.startsWith('D')?label:code+' · '+label)}</small>`:''}</span>
  </button>`;
}
function renderMetroStations(query='') {
  return matchingMetroStations(query).map(({station,index})=>
    metroOption(station,`data-metro-station="${index}" aria-pressed="${String(index)===filter.station}"`)
  ).join('') || '<p class="muted">Станция не найдена.</p>';
}
function searchPage(step) {
  const back={custom:'#search',area:filter.customSport?'#search/custom':'#search',radius:'#search/area',results:'#search/radius'}[step]||(accountWorkspace?workspaceUrl:'/');
  const backLink=`<a class="button search-back" href="${back}" aria-label="Назад">${backIcon}</a>`;
  const stepHeading=label=>`<div class="search-step-heading">${backLink}<p class="search-step-label">${label}</p></div>`;
  if (step==='custom') return `<article class="search-panel">${stepHeading('Шаг 2 из 4')}
    <h2>Напишите название спорта</h2><form data-form="search-custom-sport">
      <label>Вид спорта<input name="sport" type="search" required minlength="2" maxlength="80" value="${esc(filter.sport)}" placeholder="Например, ММА"></label>
      <div class="location-tools"><button class="primary">Далее</button></div></form></article>`;
  if (step==='area') return searchArea(stepHeading(filter.customSport?'Шаг 3 из 4':'Шаг 2 из 3'));
  if (step==='radius') return searchRadius(stepHeading(filter.customSport?'Шаг 4 из 4':'Шаг 3 из 3'));
  if (step==='results') return `<section class="search-sports">${stepHeading('Результаты')}<h2>Подходящие тренеры</h2>
    <p class="muted" id="search-count" role="status"></p></section><div id="results" class="grid catalog-grid"></div>`;
  return `<article class="search-wizard search-list-step athlete-sport-picker">${stepHeading('Шаг 1 из '+(filter.customSport||filter.sport==='Другое'?4:3))}
    <h1>Выберите вид спорта</h1>${sportPicker('search',filter.customSport?'Другое':filter.sport)}
    <div class="location-tools"><button class="primary" type="button" data-next-area ${filter.sport||filter.customSport?'':'disabled'}>${sportNextLabel()}</button></div></article>`;
}
function sportNextLabel(){
  if(filter.customSport || filter.sport==='Другое')return 'Указать свой вид спорта →';
  return filter.sport?esc(filter.sport)+' · Выбрать станцию →':'Далее';
}
function normalizeSport(value) {
  return searchText(value||'').replace(/[^\p{L}\p{N}]+/gu,' ').trim()
    .replace(/^(?:mma|м м а|смешанные единоборства)$/, 'мма');
}
function relatedSports(value) {
  const groups=[
    ['мма','бокс','дзюдо','борьба','самбо','кикбоксинг','тайский бокс','грэпплинг','джиу джитсу'],
    ['каратэ','тхэквондо','кикбоксинг','дзюдо'],
    ['плавание','синхронное плавание','водное поло'],
    ['фитнес','офп','кроссфит','калистеника','пилатес'],
    ['теннис','падел','сквош','настольный теннис','бадминтон'],
    ['бег','легкая атлетика','триатлон'],
  ];
  return groups.filter(group=>group.includes(value)).flat().filter(item=>item!==value);
}
function similarSportName(a,b) {
  if (!a || !b || Math.min(a.length,b.length)<4) return false;
  if (a.includes(b)||b.includes(a)) return true;
  if (Math.abs(a.length-b.length)>2) return false;
  let previous=Array.from({length:b.length+1},(_,i)=>i);
  for (let i=1;i<=a.length;i++) {
    const current=[i];
    for (let j=1;j<=b.length;j++) {
      current[j]=Math.min(previous[j]+1,current[j-1]+1,previous[j-1]+Number(a[i-1]!==b[j-1]));
    }
    previous=current;
  }
  return previous[b.length]<=Math.max(1,Math.floor(Math.max(a.length,b.length)/4));
}
function renderSearchResults() {
  const term=normalizeSport(filter.sport);
  const nearby = state.coaches.filter(coach=>!coach.samplePhoto)
    .map(coach=>({...coach,km:Array.isArray(coach.point) ? distance(coach.point) : null}))
    .filter(coach=>coach.km!==null && coach.km<=filter.radius
      && (filter.direction!=='travel' || (coach.travel>0 && coach.travel>=coach.km)))
    .sort((a,b)=>a.km-b.km);
  const matches=nearby.filter(coach=>{
    const sport=normalizeSport(coach.sport);
    if (sport===term) return true;
    return filter.customSport&&[sport,normalizeSport(coach.specialty)].some(text=>text.includes(term));
  });
  const related=new Set(filter.customSport?relatedSports(term):[]);
  const available=new Set(nearby.map(coach=>normalizeSport(coach.sport)));
  const choices=sportChoices().filter(sport=>sport!=='Другое' && normalizeSport(sport)!==term);
  const similar=filter.customSport?choices.filter(sport=>{
    const name=normalizeSport(sport);
    return related.has(name)||similarSportName(term,name);
  }):[];
  const suggestions=similar.length?similar:filter.customSport?choices.filter(sport=>available.has(normalizeSport(sport))):[];
  suggestions.sort((a,b)=>Number(available.has(normalizeSport(b)))-Number(available.has(normalizeSport(a))));
  document.querySelector('#results').innerHTML = matches.map(coach=>trainerCard(coach,'search')).join('') ||
    `<article class="search-empty"><h3>Тренеры не найдены</h3>
      <p class="muted">${suggestions.length?(similar.length?'Похожие виды спорта':'Другие виды спорта рядом'):state.coaches.length?'Попробуйте увеличить радиус или выбрать другой вид спорта.':'Опубликованных анкет тренеров пока нет.'}</p>
      ${suggestions.length?`<div class="location-tools">${suggestions.slice(0,5).map(sport=>`<button type="button" data-related-sport="${esc(sport)}">${esc(sport)}</button>`).join('')}</div>`:''}
      <div class="location-tools"><a class="button" href="#search/radius">Изменить радиус</a><a class="button" href="#search">Выбрать другой спорт</a></div>
    </article>`;
  document.querySelector('#search-count').textContent =
    `Найдено: ${matches.length} · ${filter.sport} · радиус ${filter.radius} км`;
}
function searchArea(stepHeading) {
  return `<article class="search-panel search-list-step search-metro-step">${stepHeading}<h1>Выберите станцию</h1>
    <div class="metro-picker-body">
      <div class="st-area"><button data-stops="area" type="button">По геолокации</button><input id="metro-query" type="search" aria-label="Название станции или линии" placeholder="Метро, МЦК или МЦД" autocomplete="off">
      </div><div id="metro-options" class="metro-options">${renderMetroStations()}</div>
    </div>
  <div class="location-tools"><button type="button" class="primary" data-next-radius>Далее</button></div></article>`;
}
// Same 2GIS source and renderer as Android.
let searchLibrary;
function loadSearchLibrary() {
  if (!searchLibrary) {
    searchLibrary=Promise.all(['css','js'].map(ext=>new Promise((resolve,reject)=>{
      const asset=document.createElement(ext==='css'?'link':'script');
      const url='/map/maplibre-gl.'+ext+'?v=4.7.1';
      if(ext==='css'){asset.rel='stylesheet';asset.href=url;}else asset.src=url;
      asset.onload=resolve;
      asset.onerror=()=>{asset.remove();reject(new Error('MapLibre unavailable'));};
      document.head.append(asset);
    }))).catch(error=>{searchLibrary=null;throw error;});
  }
  return searchLibrary;
}
function radiusPolygon([lat,lon],km) {
  const rad=Math.PI/180, a=lat*rad, d=km/6371;
  const ring=[];
  for(let i=0;i<96;i++){
    const b=i*Math.PI/48;
    const y=Math.asin(Math.sin(a)*Math.cos(d)+Math.cos(a)*Math.sin(d)*Math.cos(b));
    const x=Math.atan2(Math.sin(b)*Math.sin(d)*Math.cos(a),Math.cos(d)-Math.sin(a)*Math.sin(y));
    ring.push([lon+x/rad,y/rad]);
  }
  ring.push(ring[0]);
  return {type:'Polygon',coordinates:[ring]};
}
async function drawSearchRadius() {
  const el=document.getElementById('search-map');
  if (!el || !filter.center) return;
  if (el.fitZone) return el.fitZone();
  if (el.dataset.loading) return;
  el.dataset.loading='1';
  const hint=el.querySelector('span');
  const fail=()=>{el.classList.add('map-unavailable');hint.hidden=false;hint.textContent='Карта недоступна. Радиус можно выбрать ниже.';};
  try {
    await loadSearchLibrary();
    if(!el.isConnected)return;
    const center=[...filter.center], point=[center[1],center[0]];
    const map=TempoMap.create({container:el.firstElementChild,center:point,zoom:11},fail);
    const marker=document.createElement('div');
    marker.className='zone-origin';
    new maplibregl.Marker({element:marker}).setLngLat(point).addTo(map);
    el.fitZone=()=>{
      const polygon=radiusPolygon(center,filter.radius);
      map.getSource('reach')?.setData(polygon);
      const ring=polygon.coordinates[0];
      map.fitBounds([[ring[72][0],ring[48][1]],[ring[24][0],ring[0][1]]],{padding:32,duration:0});
    };
    el.fitZone();
    map.on('style.load',()=>{
      el.classList.remove('map-unavailable');hint.hidden=true;
      map.addSource('reach',{type:'geojson',data:radiusPolygon(center,filter.radius)});
      map.addLayer({id:'zone',source:'reach',type:'fill',paint:{'fill-color':'#ff792e','fill-opacity':.19}});
      map.addLayer({id:'edge',source:'reach',type:'line',paint:{'line-color':'#e55a12','line-width':2.5}});
    });
    map.on('error',()=>{if(!map.getSource('reach'))fail();});
    const observer=new MutationObserver(()=>{
      if(!el.isConnected){observer.disconnect();map.remove();}
    });
    observer.observe(view,{childList:true,subtree:true});
  } catch {fail();}
}
function searchRadius(stepHeading) {
  return `<article class="search-panel">${stepHeading}<h2>Зона поиска</h2>
  <div class="search-radius">
    <p class="zone-caption">${esc(filter.station!==''&&metroStations[filter.station]?metroStationLabel(metroStations[filter.station]):'Ваша точка')} · радиус по прямой</p>
    <div id="search-map"><div class="zone-surface" aria-label="Карта зоны поиска"></div><span role="status">Загружаем карту…</span></div>
    <div class="radius-heading"><label for="radius">Радиус поиска</label><output id="radius-value" for="radius">${filter.radius} км</output></div>
    <input id="radius" type="range" min="1" max="25" step="1" value="${filter.radius}">
    <div class="radius-scale" aria-hidden="true"><span>1 км</span><span>25 км</span></div>
    <fieldset class="travel-options"><legend>Где пройдёт тренировка?</legend>
      <label><input type="radio" name="travel-direction" value="visit" ${filter.direction==='visit'?'checked':''}><span><strong>У тренера</strong><small>Я приеду на занятие</small></span></label>
      <label><input type="radio" name="travel-direction" value="travel" ${filter.direction==='travel'?'checked':''}><span><strong>В моём районе</strong><small>Тренер приедет ко мне</small></span></label>
    </fieldset>
    <div class="location-tools"><button class="primary" type="button" data-next-results>Показать тренеров</button></div>
  </div></article>`;
}
const intervals=Array.from({length:76},(_,i)=>String(8+Math.floor(i/6)).padStart(2,'0')+':'+String(i%6*10).padStart(2,'0'));
const rangeLabel=t=>t+' – '+String(Number(t.slice(0,2))+2).padStart(2,'0')+t.slice(2);
function timeInput(value=''){
  const local=new Date((value?Date.parse(value):Date.now())+10800000).toISOString();
  return `<label>Дата по Москве<input type="date" name="slotDay" required value="${local.slice(0,10)}" min="${new Date(Date.now()+10800000).toISOString().slice(0,10)}"></label>
  <label>Время · МСК<select name="slotStart" required><option value="">Выберите интервал</option>${intervals.map(t=>`<option value="${t}" ${value&&t===local.slice(11,16)?'selected':''}>${rangeLabel(t)}</option>`).join('')}</select></label>`;
}
function activityChart(n=30){
 const days=(state.coachStats?.yearDays||state.coachStats?.reportDays||[]).slice(-n);
 if(!days.length)return '';
 const sum=k=>days.reduce((a,d)=>a+d[k],0);
 return `<article class="visit-chart"><div class="range-tabs">${[7,30,365].map(v=>`<button type="button" data-period="${v}" aria-pressed="${v===n}">${v===365?'Год':v===30?'30 дней':'7 дней'}</button>`).join('')}</div>
 <p>Тренировки <b>${sum('trainings')}</b> · Просмотры <b>${sum('views')}</b></p>
 <div class="visit-days">${days.map((d,i)=>`<button type="button" style="${i?'':'grid-row:'+((new Date(d.day).getUTCDay()+6)%7+1)+';'}background:${['#718c7926','#8cdda9','#49b77d','#258356','#105933'][Math.min(4,d.trainings)]};${d.trainings?'color:'+(d.trainings>2?'white':'#10261a'):''}" data-detail="${esc(d.day.split('-').reverse().join('.')+' · занятий '+d.trainings+' · просмотров '+d.views)}" aria-label="${esc(d.day)} · занятий ${d.trainings}">${+d.day.slice(-2)}</button>`).join('')}</div>
 <output aria-live="polite">Выберите день · чем темнее зелёный, тем больше занятий</output></article>`;
}
document.addEventListener('click',async e=>{
 const el=e.target.closest('[data-period],[data-detail],[data-scan]');
 if(!el)return;
 if(el.dataset.period){
   const chart=el.closest('.visit-chart');
   const parent=chart.parentElement;
   chart.outerHTML=activityChart(+el.dataset.period);
   const area=parent.querySelector('.visit-days');area.scrollLeft=area.scrollWidth;return;
 }
 if(el.dataset.detail){el.closest('article').querySelector('output').textContent=el.dataset.detail;return}
 const surface=el.closest('[data-chat-peer]');
 const box=document.createElement('dialog');
 box.className='scan-window';
 box.setAttribute('aria-label','Сканирование QR-кода тренировки');
 box.innerHTML='<h2>Сканировать QR-код</h2><p>Попросите спортсмена открыть код и поместите его в рамку.</p><div class="scan-frame"><video muted playsinline aria-label="Изображение с камеры"></video><span class="scan-guide" aria-hidden="true"><i></i></span></div><p role="status" aria-live="polite">Подключаем камеру…</p><div class="scan-actions"><button type="button" data-scan-retry hidden>Попробовать снова</button><button type="button" data-scan-close>Закрыть</button></div>';
 document.body.append(box);box.showModal();
 const video=box.querySelector('video'),msg=box.querySelector('[role=status]'),retry=box.querySelector('[data-scan-retry]');
 let attempt=0;
 const stop=()=>{video.srcObject?.getTracks().forEach(t=>t.stop());video.srcObject=null};
 box.querySelector('[data-scan-close]').onclick=()=>box.close();
 box.onclose=()=>{attempt++;stop();box.remove()};
 const start=async()=>{
   const current=++attempt;stop();retry.hidden=true;video.hidden=false;
   msg.textContent='Подключаем камеру…';
   try{
     if(!navigator.mediaDevices?.getUserMedia)throw new Error('Камера недоступна. Откройте сайт по HTTPS и разрешите доступ к камере.');
     const stream=await navigator.mediaDevices.getUserMedia({video:{facingMode:{ideal:'environment'}}});
     if(!box.open||current!==attempt){stream.getTracks().forEach(t=>t.stop());return}
     video.srcObject=stream;
     await video.play();
     const canvas=document.createElement('canvas'),ctx=canvas.getContext('2d',{willReadFrequently:true});
     const size=canvas.width=canvas.height=Math.min(960,video.videoWidth,video.videoHeight);
     if(!size)throw new Error('Камера не передала изображение. Попробуйте снова.');
     msg.textContent='Держите камеру неподвижно';
     while(box.open&&surface.isConnected&&current===attempt){
       const w=Math.max(video.videoWidth,video.videoHeight);
       ctx.fillStyle='#fff';ctx.fillRect(0,0,size,size);
       const width=video.videoWidth*size/w,height=video.videoHeight*size/w;
       ctx.drawImage(video,(size-width)/2,(size-height)/2,width,height);
       const hit=window.jsQR(ctx.getImageData(0,0,size,size).data,size,size);
       if(hit && !/^svtp:[A-Za-z0-9_-]{43}$/.test(hit.data))msg.textContent='Нужен QR-код из карточки тренировки';
       else if(hit){
         stop();video.hidden=true;msg.textContent='Проверяем код…';
         await api('attendance',{id:el.dataset.scan,code:hit.data});
         if(!box.open||current!==attempt)return;
         box.close();void updateChat(surface);return;
       }
       await new Promise(resolve=>setTimeout(resolve,180));
     }
     if(box.open&&current===attempt)box.close();
   }catch(err){
     if(!box.open||current!==attempt)return;
     stop();video.hidden=true;
     msg.textContent=err.name==='NotAllowedError'?'Разрешите доступ к камере в настройках браузера.':err.message||'Не удалось открыть камеру.';
     retry.hidden=false;
   }
 };
 retry.onclick=()=>void start();
 void start();
});
function bookingSchedule(coach){
  const choices=state.hourlyBookingSupported?[30,60,90,120]:[30,90,120];
  const initial=choices.includes(60)?60:120;
  return `<section class="booking-schedule" aria-label="Дата и время занятия">
    <output aria-live="polite"></output>
    <div data-step="1">
      <div class="week-bar"><button type="button" data-week="-1" aria-label="Предыдущая неделя">‹</button>
      <strong aria-live="polite"></strong><button type="button" data-week="1" aria-label="Следующая неделя">›</button></div>
      <div class="week-days"></div>
      <strong>Длительность, мин</strong>
      <div class="slot-choices" role="group" aria-label="Длительность в минутах">${choices.map(n=>`<button type="button" data-length="${n}" aria-pressed="${n===initial}">${n}</button>`).join('')}</div>
      ${coach.groupTraining?'<label>Формат<select name="format"><option value="private">Личная тренировка</option><option value="group">Групповая тренировка</option></select></label>':''}
      ${coach.negotiable?'<label>Ваша цена за занятие, ₽<input type="number" inputmode="numeric" name="offer" required min="1" max="100000" step="1" placeholder="Укажите сумму"></label>':''}
    </div>
    <div data-step="2" hidden>
      <div class="time-status" role="status"></div>
      <button type="button" class="time-retry" hidden>Повторить проверку</button>
      <div class="slot-choices" role="group" aria-label="Время начала" data-hours></div>
      <div class="slot-choices" role="group" aria-label="Уточнить время" data-minutes></div>
      <strong data-period-label></strong>
    </div>
    <div data-step="3" hidden><strong data-confirm></strong><span>Тренер получит заявку после отправки. Проверьте ответ в «Расписании» на главной.</span></div>
    <input type="hidden" name="durationMinutes" value="${initial}">
    <input type="hidden" name="time">
  </section>`;
}
function setupBookingSchedule(widget){
  const day=86400000;
  const today=()=>Math.floor((Date.now()+10800000)/day);
  const iso=n=>new Date(n*day).toISOString().slice(0,10);
  const format=(n,opts)=>new Date(n*day).toLocaleDateString('ru-RU',{timeZone:'UTC',...opts});
  const get=selector=>widget.querySelector(selector);
  const form=widget.closest('form'), action=form.querySelector('.booking-buttons button'), back=form.querySelector('.booking-buttons a');
  const coach=state.coaches.find(c=>c.id===form.dataset.id);
  const fields=form.elements;
  const duration=()=>Number(fields.durationMinutes.value);
  const group=()=>fields.format?.value==='group';
  const date=t=>iso(chosen)+'T'+t;
  const future=t=>Date.parse(date(t)+'+03:00')>Date.now();
  let chosen=today(), step=1, revision=0, selected='', free=[], loading=false, failed=false;
  if(!future('20:30'))chosen++;
  let first=chosen-(new Date(chosen*day).getUTCDay()+6)%7;
  const earliest=()=>today()+(Date.parse(iso(today())+'T20:30+03:00')<=Date.now()?1:0);
  function drawDays(){
    const min=earliest();
    get('[data-week="-1"]').disabled=first<=min;
    get('.week-bar strong').textContent=format(first,{day:'numeric',month:'short'})+' — '+format(first+6,{day:'numeric',month:'short'});
    get('.week-days').innerHTML=Array.from({length:7},(_,i)=>{
      const n=first+i;
      return `<button type="button" data-day="${n}" aria-pressed="${n===chosen}" aria-label="${format(n,{weekday:'long',day:'numeric',month:'long'})}" ${n<min?'disabled':''}><span>${['Пн','Вт','Ср','Чт','Пт','Сб','Вс'][i]}</span><b>${new Date(n*day).getUTCDate()}</b></button>`;
    }).join('');
  }
  function timeButtons(){
    const hours=new Map();
    for(const t of free)if(!hours.has(t.slice(0,2)))hours.set(t.slice(0,2),t);
    const slot=(t,current)=>`<button type="button" data-slot="${t}" aria-pressed="${current}">${t}</button>`;
    get('[data-hours]').innerHTML=[...hours.values()].map(t=>{
      const active=t.slice(0,2)===selected.slice(0,2);
      return slot(active?selected:t,active);
    }).join('');
    const minutes=free.filter(t=>t.slice(0,2)===selected.slice(0,2));
    get('[data-minutes]').innerHTML=minutes.length>1?'<small>Варианты в этом часу</small>'+minutes.map(t=>slot(t,t===selected)).join(''):'';
  }
  function sync(){
    const ok=free.includes(selected)&&future(selected);
    fields.time.value=ok?date(selected):'';
    const dayLabel=format(chosen,{day:'numeric',month:'long'});
    const period=ok?selected+' – '+new Date(Date.parse(date(selected)+'Z')+duration()*60000).toISOString().slice(11,16)+' МСК':'';
    const total=coach.negotiable?Number(fields.offer.value):Math.ceil(coach.price*duration()/60);
    const price=form.parentElement.querySelector('.booking-price');
    price.querySelector('span').textContent=duration()+' мин';
    price.querySelector('strong').textContent=coach.negotiable&&total<=0?'Предложите цену':money(total);
    widget.querySelectorAll('[data-step]').forEach(el=>el.hidden=Number(el.dataset.step)!==step);
    get('output').textContent=step+' из 3 · '+['Выберите день','Время на '+dayLabel,'Проверьте заявку'][step-1];
    get('.time-status').textContent=loading?'Ищем свободное время…':failed?'Не удалось проверить расписание.':!free.length?'Свободного времени нет. Выберите другой день.':!ok?'Это время уже прошло. Обновите расписание.':'Свободное время по Москве';
    get('.time-retry').hidden=loading||(!failed&&(!free.length||ok));
    get('[data-period-label]').textContent=period;
    get('[data-confirm]').textContent=[group()?'Групповая тренировка':'Личная тренировка',dayLabel,period].join(' · ');
    action.textContent=['Выбрать время','Проверить заявку','Отправить заявку'][step-1];
    action.disabled=step===1?!future('20:30'):!ok;
    back.textContent=step===1?'Отмена':'Назад';
    return ok;
  }
  async function check(){
    const ticket=++revision;
    free=[];selected='';loading=true;failed=false;
    timeButtons();sync();
    try{
      const data=await api('booking-availability',{coachId:form.dataset.id,date:iso(chosen),group:group(),durationMinutes:duration()});
      if(ticket!==revision||!widget.isConnected)return;
      if(!Array.isArray(data.busy))throw new Error();
      const busy=new Set(data.busy);
      free=intervals.filter(t=>future(t)&&!busy.has(t));
      selected=free[0]||'';
    }catch{
      if(ticket!==revision||!widget.isConnected)return;
      failed=true;
    }
    loading=false;timeButtons();sync();
  }
  get('.time-retry').onclick=check;
  if(fields.offer)fields.offer.oninput=sync;
  widget.addEventListener('click',e=>{
    const button=e.target.closest('button');
    if(!button||button.disabled)return;
    const {day,week,length,slot}=button.dataset;
    if(week){
      first+=Number(week)*7;
      chosen=Math.max(earliest(),chosen+Number(week)*7);
      drawDays();
    }else if(day||length){
      if(day)chosen=Number(day);else fields.durationMinutes.value=length;
      button.parentElement.querySelectorAll('button').forEach(b=>b.setAttribute('aria-pressed',String(b===button)));
    }else if(slot){
      selected=slot;
      const group=button.parentElement;
      timeButtons();
      group.querySelector('[data-slot="'+slot+'"]')?.focus({preventScroll:true});
    }
    sync();
  });
  const switchTo=n=>{
    step=n;revision++;
    if(n===1)drawDays();
    if(n===2&&!free.length)void check();else sync();
    const out=get('output');
    out.tabIndex=-1;out.focus({preventScroll:true});
    out.scrollIntoView({block:'nearest'});
  };
  form.addEventListener('recheck',()=>{free=[];switchTo(2)});
  back.onclick=e=>{if(step>1){e.preventDefault();switchTo(step-1)}};
  form.addEventListener('submit',e=>{
    if(step===3&&sync())return;
    e.preventDefault();e.stopPropagation();
    if(step===1){free=[];switchTo(2)}
    else if(step===2&&sync())switchTo(3);
    else {free=[];switchTo(2)}
  });
  drawDays();sync();
}
function bookingReceipt(coachId, key) {
  const item=state.bookings?.find(b=>encodeURIComponent(b.id)===key&&b.coachId===coachId);
  if(!item||item.status!=='pending'||!item.agreed?.includes(state.user.id))return cabinet(key);
  const coach=state.coaches.find(c=>c.id===coachId)||item.coach;
  return `<article class="booking-panel booking-sent" role="status">
    ${rikoFox(7)}
    <h1>Заявка отправлена</h1>
    <p>Ждём подтверждения тренера. Ответ появится в разделе «Мои тренировки».</p>
    <div class="booking-summary"><strong>${esc(coach?.name||'Тренировка')}</strong>
      <span>${date(item.time)} · МСК</span>
      <span>${item.group?'Групповая':'Личная'} · ${item.durationMinutes||60} мин · ${money(item.price)}</span></div>
    <a class="button primary" href="#cabinet/${encodeURIComponent(item.id)}">Мои тренировки</a>
    ${item.chatPeerId?`<a class="button" href="#chat/${encodeURIComponent(item.chatPeerId)}">Написать тренеру</a>`:''}
    <a href="#home">На главную</a>
  </article>`;
}
function book(id) {
  if(page()[2]==='sent')return bookingReceipt(id,page()[3]);
  if (state.account?.ownCoachId===id) return '<article><p>Нельзя записаться к самому себе.</p><a class="button" href="/account#catalog">Все тренеры</a></article>';
  const coach = state.coaches.find(c=>c.id===id);
  if (!coach) return '<p>Тренер не найден.</p>';
  const photo = coach.hasPhoto ? '/photo/'+encodeURIComponent(coach.id) : coach.samplePhoto;
  const [, ,from,index]=page();
  const returnLink=from==='chat'?'#chat/'+encodeURIComponent(coach.id):'#trainer/'+encodeURIComponent(coach.id)+bookingOrigin(from,index);
  return `<a class="button page-back" href="${returnLink}">${backIcon} ${page()[2]==='chat'?'В чат':'К анкете тренера'}</a>
    <article class="booking-panel">
      <h1>Запись на тренировку</h1>
      <div class="booking-person">${photo?`<img src="${esc(photo)}" alt="">`:''}
        <div><strong>${esc(coach.name)}</strong><div>${esc(coach.sport)} · ${esc(metroText(coach))}</div></div>
      </div>
      <div class="booking-price"><span></span><strong></strong></div>
      <form data-form="book" data-id="${esc(coach.id)}">
        ${bookingSchedule(coach)}
        <div class="booking-buttons"><a class="button" href="${returnLink}">Отмена</a>
        <button class="primary">Отправить заявку</button></div>
      </form>
    </article>`;
}
const requestDrafts = new Map();
function requestDraft() {
  const userId = state.user.id;
  if (!requestDrafts.has(userId)) requestDrafts.set(userId,{id:'draft:'+userId,draft:true,sport:'',metro:state.user.preferredMetro||'',metroStops:savedStops(state.user),budget:'',description:state.user.goal||''});
  return requestDrafts.get(userId);
}
function trainingRequestPage(tab) {
  const draft = requestDraft();
  const trainers = tab==='trainers';
  const sports = catalogSports();
  const options = (entries,value) => entries.map(name=>`<option value="${esc(name)}" ${name===value?'selected':''}>${esc(name)}</option>`).join('');
  const header = `<a class="button page-back" href="#requests">${backIcon} К заявкам</a><div class="request-heading"><h1>Новая заявка</h1></div>
    <nav class="request-tabs" aria-label="Разделы новой заявки">
      <a href="#new-request" ${!trainers?'aria-current="page"':''}>Детали</a>
      <a href="#new-request/trainers" ${trainers?'aria-current="page"':''}>Тренеры</a>
    </nav>`;
  if (!sports.length) return `<a class="button page-back" href="#requests">${backIcon} К заявкам</a>${noTrainers()}`;
  if (trainers) return header+requestTrainerPanel(draft);
  return header+`<article class="request-form">
    <p class="muted">Укажите, где и чем хотите заниматься. Тренеры смогут предложить время и цену после публикации.</p>
    <form data-form="training-request">
      <div class="grid"><label>Вид спорта<select name="sport" required><option value="">Выберите спорт</option>${options(sports,draft.sport)}</select></label>
      ${metroField(draft,'metro','Удобные станции')}</div>
      <label>Бюджет за занятие, ₽<input name="budget" type="number" min="0" max="100000" value="${esc(draft.budget)}" required></label>
      <label>Что хотите от тренировки?<textarea name="description" rows="4" maxlength="600" placeholder="Например, хочу научиться подавать в теннисе и могу заниматься по вечерам" required>${esc(draft.description)}</textarea></label>
      <button class="primary">Опубликовать заявку</button>
    </form></article>`;
}
const requestLabels = {open:'Ожидает предложений',matched:'Тренер выбран',closed:'Закрыта'};
const requestTabs = [['details','Детали'],['offers','Отклики'],['trainers','Тренеры']];
const requestTrainerFilters = new Map();
function requestTrainerFilter(request) {
  if (!requestTrainerFilters.has(request.id)) requestTrainerFilters.set(request.id,{sport:request.sport,metro:''});
  return requestTrainerFilters.get(request.id);
}
function requestTrainerPanel(request) {
  const values = requestTrainerFilter(request);
  const options = (options,selected) => [...new Set(options)].sort((a,b)=>a.localeCompare(b,'ru')).map(value=>
    `<option value="${esc(value)}" ${value===selected?'selected':''}>${esc(value)}</option>`).join('');
  return `<article class="grid catalog-filters">
    <label>Вид спорта<select id="request-trainer-sport"><option value="">Все виды спорта</option>${options(state.coaches.map(coach=>coach.sport),values.sport)}</select></label>
    <label>Метро<select id="request-trainer-metro"><option value="">Все станции</option>${options([...metroNames(request),...state.coaches.flatMap(metroNames)].filter(Boolean),values.metro)}</select></label>
  </article><p id="request-trainer-count" class="muted" role="status"></p><div id="request-trainers" class="grid catalog-grid"></div>`;
}
function updateRequestTrainers(request) {
  const {sport,metro} = requestTrainerFilter(request);
  const matches = state.coaches.filter(coach=>(!sport || coach.sport===sport) && (!metro || metroNames(coach).includes(metro)));
  document.querySelector('#request-trainer-count').textContent = 'Найдено: '+matches.length;
  document.querySelector('#request-trainers').innerHTML = matches.map(coach=>trainerCard(coach,request.draft?'draft':'request/'+encodeURIComponent(request.id)+'/trainers')).join('') ||
    '<p>Опубликованных анкет тренеров пока нет.</p>';
}
function requestDetail(id, tab) {
  const request = state.trainingRequests?.find(item=>item.id===id);
  if (!request) return `<a class="button page-back" href="#requests">${backIcon} К заявкам</a><p>Заявка не найдена.</p>`;
  const open = request.status==='open';
  const offers = (state.bookings||[]).filter(booking=>booking.requestId===id);
  const active = requestTabs.some(([key])=>key===tab)?tab:'details';
  const base = '#request/'+encodeURIComponent(id)+'/';
  const header = `<a class="button page-back" href="#requests">${backIcon} К заявкам</a>
    <div class="request-heading"><span class="tag">${requestLabels[request.status]}</span><h1>${esc(request.sport)} · ${esc(metroText(request))}</h1></div>
    <nav class="request-tabs" aria-label="Разделы заявки">${requestTabs.map(([key,label])=>
      `<a href="${base+key}" ${key===active?'aria-current="page"':''}>${label}${key==='offers'?` <span class="tag">${offers.length}</span>`:''}</a>`).join('')}</nav>`;
  if (active==='trainers') return header+requestTrainerPanel(request);
  if (active==='details') return header+`<article class="request-form">
    <p class="request-description">${esc(request.description)}</p><p><strong>Бюджет до ${money(request.budget)}</strong></p>
    ${open?`<details class="request-editor"><summary>Изменить описание или бюджет</summary>
      <form data-form="edit-request" data-id="${request.id}">
      <label>Описание<textarea name="description" rows="4" maxlength="600" required>${esc(request.description)}</textarea></label>
      <label>Бюджет за занятие, ₽<input name="budget" type="number" min="0" max="100000" value="${request.budget}" required></label>
      <button class="primary">Сохранить изменения</button></form></details>
      <details class="request-editor"><summary>Закрыть заявку</summary><p class="muted">Тренеры больше не смогут откликнуться. Не выбранные предложения будут отменены.</p>
      <button type="button" data-close-request="${request.id}">Подтвердить закрытие</button></details>`:''}</article>`;
  return header+`<div class="row"><h2>Отклики тренеров <span class="tag">${offers.length}</span></h2><button data-refresh>Обновить</button></div>
    <div class="grid request-grid">${offers.map(offer=>{
      const coach = state.coaches.find(item=>item.id===offer.coachId);
      const selectable=open && offer.status==='pending' && !offer.agreed.includes(state.user.id);
      const photo=coach?.hasPhoto?'/photo/'+encodeURIComponent(coach.id):coach?.samplePhoto;
      return `<article><div class="row">${photo?`<img class="offer-photo" src="${esc(photo)}" alt="">`:''}<span class="tag">${statuses[offer.status]}</span></div>
        <h3>${coach?`<a class="button" href="#trainer/${encodeURIComponent(coach.id)}/request/${request.id}/offers">${esc(coach.name)}</a>`:'Анкета недоступна'}</h3>
        <p>${date(offer.time)} · <strong>${money(offer.price)}</strong></p>
        ${selectable?`<div data-booking="${offer.id}" data-version="${offer.version}"><button type="button" class="primary" data-action="accept">Выбрать тренера</button></div>`:''}</article>`;
    }).join('') || '<p>Пока откликов нет. Они появятся здесь, когда тренеры предложат время и цену.</p>'}</div>`;
}
function noTrainers(){
  return '<article class="directory-empty"><h2>Пока нет тренеров</h2><p>Создать заявку можно будет, когда в каталоге появится первая анкета.</p><a class="button" href="#catalog">Все тренеры</a></article>';
}
function trainingRequestsPage(filterName) {
  const coach = state.user.role==='coach';
  const requests=state.trainingRequests||[];
  const offered=filterName==='offered';
  const items=coach?requests.filter(request=>Boolean(request.offered)===offered):requests;
  const canCreate=!coach && catalogSports().length>0;
  if(!coach && !items.length)return `<a class="button page-back" href="#home">${backIcon} На главную</a>
    <div class="athlete-requests-heading"><h1>Мои заявки</h1></div>
    ${canCreate?`<article class="directory-empty"><h2>Найдём тренера для вас</h2>
      <p>Укажите вид спорта, удобную станцию и бюджет. Здесь появятся ваши заявки и предложения тренеров.</p>
      <a class="button primary" href="#new-request">Создать заявку</a></article>`:noTrainers()}`;
  const filters=coach?`<nav class="coach-training-filters coach-request-filters" aria-label="Фильтры заявок">
    <a class="button" href="#requests" ${!offered?'aria-current="page"':''}>Новые <span>${requests.filter(request=>!request.offered).length}</span></a>
    <a class="button" href="#requests/offered" ${offered?'aria-current="page"':''}>С откликом <span>${requests.filter(request=>request.offered).length}</span></a>
    </nav>`:'';
  return `${coach?'':`<a class="button page-back" href="#home">${backIcon} На главную</a>`}
    <div class="row${coach?' coach-requests-heading':' athlete-requests-heading'}"><h1>${coach?'Открытые заявки':'Мои заявки'}</h1>
    ${coach?'<button type="button" data-refresh>Обновить</button>':canCreate?'<a class="button primary" href="#new-request">Создать заявку</a>':''}</div>
    ${filters}<div class="grid request-grid">${items.map(request=>`<article><div class="row"><span class="tag">${esc(request.sport)}</span><strong>До ${money(request.budget)}</strong></div>
      <h2>${esc(metroText(request))}</h2>${coach&&request.athleteName?`<p class="muted">${esc(request.athleteName)}</p>`:''}<p class="request-description">${esc(request.description)}</p>
      ${coach ? (request.offered ? '<p class="muted">Предложение отправлено</p>' : `<details class="request-editor"><summary>Предложить тренировку</summary><form data-form="training-offer" data-id="${esc(request.id)}">
        ${timeInput()}<label>Цена, ₽<input name="price" type="number" min="0" max="100000" value="${Number(request.budget)}" required></label><button class="primary">Отправить предложение</button></form></details>`)
        : `<span class="tag">${requestLabels[request.status]}</span><p><a class="button" href="#request/${encodeURIComponent(request.id)}">Открыть заявку</a></p>`}</article>`).join('') || (coach?`<article class="coach-requests-empty"><h2>${offered?'Откликов пока нет':'Новых заявок пока нет'}</h2><p class="muted">${offered?'Здесь будут заявки, на которые вы предложили тренировку.':'Новые заявки спортсменов появятся здесь.'}</p></article>`:'')}</div>`;
}
function trainingInformation(booking, snapshot={}) {
  const coach=state.coaches.find(item=>item.id===booking.coachId)
    || (state.ownCoach?.id===booking.coachId?state.ownCoach:booking.coach);
  const place=snapshot.place||coach?.place||'Место уточняется';
  const point=coach?.trainingPoint;
  const located=Array.isArray(point)&&point.length===2&&point.every(Number.isFinite);
  const destination=located?point.join(','):place==='Место уточняется'?'':'Москва, '+place;
  const map=destination?TempoMap.link(destination,located?point:null):'';
  const photo=coach?.hasPhoto||state.ownCoach?.id===booking.coachId&&state.user?.hasCoachPhoto
    ? '/photo/'+encodeURIComponent(booking.coachId):coach?.samplePhoto;
  return {coach,place,map,photo,located};
}

function chatTrainingCard(message,peer) {
  const snapshot=message.training;
  const between=b=>b.coachId===peer||b.athleteId===peer;
  const bookings=(state.bookings||[]).filter(between);
  const matches=bookings.filter(b=>Date.parse(b.time)===Date.parse(snapshot.time));
  const booking=bookings.find(b=>String(b.id)===String(snapshot.id??message.id))
    || (matches.length===1?matches[0]:null);
  const item=booking||snapshot;
  const {place,map}=trainingInformation(booking||{coachId:peer},booking?.time!==snapshot.time?{}:snapshot);
  const title=booking?(booking.group?'Групповая тренировка':'Личная тренировка'):(message.text.startsWith('Групповая')?'Групповая тренировка':'Тренировка');
  return `<div class="chat-training-card">
    <div class="chat-training-head"><span aria-hidden="true">${menuIcons['calendar-days']}</span><strong>${esc(title)}</strong></div>
    <time datetime="${esc(item.time)}">${esc(date(item.time))} МСК</time>
    <span class="chat-training-location">${esc(place)}${Number.isFinite(item.price)?' · '+esc(money(item.price)):''}</span>
    ${booking||map?`<div class="chat-training-actions">
      ${booking?`<a class="chat-training-details" href="#training/${encodeURIComponent(booking.id)}/${encodeURIComponent(peer)}">Детали <span aria-hidden="true">›</span></a>`:''}
      ${map?`<a class="chat-training-map" href="${esc(map)}" target="_blank" rel="noopener noreferrer" aria-label="Открыть 2ГИС">2ГИС <span aria-hidden="true">↗</span></a>`:''}
    </div>`:''}</div>`;
}

function trainingDetailsPage(id,peer) {
  const booking=(state.bookings||[]).find(item=>encodeURIComponent(item.id)===id);
  const chat=peer && booking && [booking.coachId,booking.athleteId].some(value=>encodeURIComponent(value)===peer)?'#chat/'+peer:'#cabinet';
  const back=`<a class="button page-back" href="${esc(chat)}">${backIcon} ${chat==='#cabinet'?'К тренировкам':'В чат'}</a>`;
  if(!booking)return back+'<article><h1>Тренировка недоступна</h1></article>';
  const {coach,place,map,photo,located}=trainingInformation(booking);
  const duration=booking.durationMinutes||120;
  const end=new Date(Date.parse(booking.time)+duration*60000);
  const endLabel=new Intl.DateTimeFormat('ru-RU',{hour:'2-digit',minute:'2-digit',timeZone:'Europe/Moscow'}).format(end);
  const status=booking.lesson?(booking.lesson.finished?'Завершена':'Идёт тренировка'):statuses[booking.status];
  return `${back}<section class="training-detail-blocks"><article><div class="training-detail-coach">${photo?`<img src="${esc(photo)}" alt="">`:''}<div><small>${coachApp?'Спортсмен':'Тренер'}</small><h2>${esc(coachApp?booking.athleteName||'Спортсмен':coach?.name||'Тренер')}</h2>${coach?.sport?`<p>${esc(coach.sport)}</p>`:''}</div></div>
    <p class="app-time">${esc(status||'Уточняется')}</p><h3>${esc(date(booking.time))} — ${esc(endLabel)} МСК</h3></article>
    <article><h2>Условия занятия</h2><dl><div><dt>Формат</dt><dd>${booking.group?'Групповая':'Личная'}</dd></div><div><dt>Длительность</dt><dd>${duration} мин</dd></div><div><dt>Стоимость</dt><dd>${esc(money(booking.price))}</dd></div></dl></article>
    <article><h2>Место встречи</h2><p>${esc(place)}</p>${map?`<a class="button" href="${esc(map)}" target="_blank" rel="noopener noreferrer">Открыть в 2ГИС <span aria-hidden="true">↗</span></a>`:'' }${!located?'<p class="muted">Точный адрес можно уточнить в чате.</p>':''}</article>
    <article><h2>Действия</h2><a class="button primary" href="#chat/${encodeURIComponent(coachApp?booking.athleteId:booking.coachId)}">Открыть чат</a><a class="button" href="#cabinet">Управление записью</a></article></section>`;
}
function cabinet(filterName) {
  const user = state.user;
  const coachRole = user.role==='coach';
  const title = 'Тренировки';
  const name = esc(user.name);
  const initial = esc(user.name.trim().slice(0,1).toUpperCase());
  const needsReply=booking=>booking.status==='pending'&&!booking.agreed?.includes(user.id);
  const bookings=state.bookings||[];
  const now=Date.now();
  const inFuture=booking=>Date.parse(booking.time)>now;
  const upcoming=booking=>booking.lesson&&!booking.lesson.finished||inFuture(booking)&&['confirmed','pending'].includes(booking.status);
  const tabs=[
    ['upcoming','Предстоящие',upcoming,'Предстоящих тренировок пока нет.'],
    ['reply','Ждут ответа',booking=>inFuture(booking)&&needsReply(booking),'Нет заявок, которые ждут вашего ответа.'],
    ['history','История',booking=>!upcoming(booking),'История тренировок пока пуста.']
  ];
  const active=tabs.find(([key])=>key===filterName)||tabs[0];
  const ordered=bookings.filter(active[2]).sort((first,second)=>{
    if(active[0]==='upcoming' && filterName) {
      const priority=Number(encodeURIComponent(second.id)===filterName)-Number(encodeURIComponent(first.id)===filterName);
      if(priority)return priority;
    }
    const difference=Date.parse(first.time)-Date.parse(second.time);
    return active[0]==='history'?-difference:Number(needsReply(second))-Number(needsReply(first))||difference;
  });
  const filters=`<nav class="coach-training-filters" aria-label="Фильтры тренировок">${tabs.map(([key,label,test])=>
    `<a class="button" href="#cabinet/${key}" ${key===active[0]?'aria-current="page"':''}>${label} <span>${bookings.filter(test).length}</span></a>`).join('')}</nav>`;
  return `${coachRole || !accountWorkspace ? '' : `<a class="button page-back" href="#home">${backIcon} На главную</a>`}<section class="dashboard-head"><div class="avatar">${user.hasAthletePhoto?'<img src="/api/athlete/photo" alt="">':user.hasCoachPhoto?`<img src="/photo/${user.id}" alt="">`:initial}</div><div><h1>${title}</h1><p class="muted">${name}</p></div></section>
  ${filters}<div class="dashboard-content dashboard-training"><section><div class="row"><h2>${active[1]}</h2><button data-refresh>Обновить</button></div>` + (ordered.map(b=>{
    const coach = state.coaches.find(c=>c.id===b.coachId) || b.coach;
    const accept = needsReply(b);
    const pending = b.status==='pending';
    const cancel = !b.lesson && ['pending','confirmed'].includes(b.status) && Date.parse(b.time)>Date.now();
    const previous = b.previous? `<p class="muted">Предыдущие условия · ${date(b.previous.time)} · ${money(b.previous.price)}</p>`:'';
    const waiting = pending ? (b.agreed?.includes(user.id)?'Ждём ответа второго участника':'Нужно ваше подтверждение'):'';
    const status=b.lesson?(b.lesson.finished?'Завершена':'Идёт тренировка'):statuses[b.status];
    return `<article class="${coachRole?'':'athlete-training-card'}">
    <header><h2>${coachRole?esc(b.athleteName):esc(coach?.name||'Тренер')}</h2><span class="tag">${status}</span></header>
    ${coach?`<p class="muted">${[coach.sport,coach.place].filter(Boolean).map(esc).join(' · ')}</p>`:''}
    <div class="training-facts"><span>${date(b.time)} · МСК</span><span>${b.group?'Групповая':'Личная'} · ${b.durationMinutes||60} мин</span><strong>${money(b.price)}</strong></div>
    ${previous}${b.lesson||waiting?`<div>${b.lesson?lessonActions({...b.lesson,id:b.id}):waiting}</div>`:''}
    <div data-booking="${b.id}" data-version="${b.version}" class="stack">
    ${accept?'<button class="primary" data-action="accept">Подтвердить условия</button>':''}
    ${pending&&user.role==='coach'?'<button data-action="decline">Отклонить</button>':''}
    ${cancel?'<button data-action="cancel">Отменить</button>':''}
    ${pending?`<details><summary>Предложить другое время или цену</summary>
    <form data-form="propose">${timeInput(b.time)}<label>Цена, ₽<input type="number" min="0" max="100000" name="price" value="${b.price}" required></label><button class="primary">Отправить предложение</button></form></details>`:''}</div></article>`;
  }).join('') || `<article><p class='muted'>${active[3]}</p></article>`) + '</section></div>';
}
function presenceLabel(lastSeen) {
  if (!lastSeen) return 'Нет данных о последнем посещении';
  return Date.now()-lastSeen<85_000 ? 'В сети' : 'Последнее посещение · '+date(lastSeen);
}
let chatTimer;
let chatEvents;
let chatEventsOwner;

let unreadSnapshot;
let chatAlertTimer;
let notificationRequest=0;
let pushWorker;
let pushEnabled=false;
let syncedPushEndpoint;
const pushOwnerKey='svoy-push-account';
function rememberPushOwner(owner) {
  try {
    if (owner) localStorage.setItem(pushOwnerKey,owner);
    else localStorage.removeItem(pushOwnerKey);
  } catch {}
}
const supportsPush=()=>('Notification' in window && 'PushManager' in window && 'serviceWorker' in navigator);
function pushRegistration() {
  return pushWorker ||= navigator.serviceWorker.register('/push-worker.js').then(()=>navigator.serviceWorker.ready)
    .catch(error=>{pushWorker=undefined;throw error;});
}
function updatePushButton() {
  for (const button of view.querySelectorAll('[data-push-settings="profile"]')) {
    button.setAttribute('aria-checked',String(pushEnabled));
    const status=button.closest('.push-preferences').querySelector('[data-push-current]');
    status.textContent=pushEnabled?'Включены на этом устройстве':'Выключены на этом устройстве';
    button.closest('.push-preferences').querySelector('[data-push-hint]').hidden=pushEnabled;
    button.closest('.push-preferences').querySelector('[data-test-push]').hidden=!pushEnabled;
  }
}
function pushSettingsPanel() {
  if (!state?.pushKey || !supportsPush()) return '';
  return `<article class="push-preferences">
    <h2>Уведомления</h2><p class="muted">Сообщения, ответы поддержки и изменения по тренировкам.</p>
    <div class="push-control"><span data-push-current>${pushEnabled?'Включены на этом устройстве':'Выключены на этом устройстве'}</span>
    <button type="button" class="push-switch" role="switch" aria-label="Уведомления на этом устройстве" aria-checked="${pushEnabled}" data-push-settings="profile"><span aria-hidden="true"></span></button></div>
    <p class="muted" data-push-hint ${pushEnabled?'hidden':''}>Уведомления будут приходить после разрешения в браузере.</p>
    <div class="push-test-row">
      <button type="button" class="button push-test" data-test-push ${pushEnabled?'':'hidden'}>Проверить звук</button>
      <p data-push-feedback role="status"></p>
    </div></article>`;
}
function pushApplicationKey() {
  return Uint8Array.from(atob(state.pushKey.replace(/-/g,'+').replace(/_/g,'/')),char=>char.charCodeAt(0));
}
async function syncPushSettings() {
  if (!state?.pushKey || !supportsPush()) return;
  try {
    const registration=await pushRegistration();
    let owner;
    try { owner=localStorage.getItem(pushOwnerKey); } catch {}
    let subscription=Notification.permission==='granted' && await registration.pushManager.getSubscription();
    pushEnabled=!!subscription && (owner===state.user?.id || syncedPushEndpoint===subscription.endpoint);
    if (pushEnabled) {
      const key=pushApplicationKey();
      const current=subscription.options?.applicationServerKey;
      const currentKey=current && new Uint8Array(current);
      if (currentKey && (currentKey.length!==key.length || !key.every((byte,index)=>currentKey[index]===byte))) {
        await api('push/unsubscribe',{endpoint:subscription.endpoint});
        await subscription.unsubscribe();
        subscription=await registration.pushManager.subscribe({userVisibleOnly:true,applicationServerKey:key});
      }
      await api('push/subscribe',{subscription:subscription.toJSON()});
      syncedPushEndpoint=subscription.endpoint;
    }
  } catch { pushEnabled=false; }
  updatePushButton();
}
async function togglePushSettings(button) {
  const feedback=button.closest('.push-preferences')?.querySelector('[data-push-feedback]')||notice;
  feedback.textContent='';
  if (!supportsPush()) {
    feedback.textContent=/iPhone|iPad|iPod/.test(navigator.userAgent)
      ?'На iPhone или iPad добавьте сайт на экран «Домой» через меню «Поделиться». Затем откройте его с домашнего экрана.'
      :'В этом браузере веб-уведомления недоступны.';
    return;
  }
  button.disabled=true;
  try {
    if (!pushEnabled && await Notification.requestPermission()!=='granted') {
      feedback.textContent=Notification.permission==='denied'
        ?'Уведомления заблокированы. Разрешите их для этого сайта в настройках браузера.'
        :'';
      return;
    }
    const registration=await pushRegistration();
    let subscription=await registration.pushManager.getSubscription();
    if (pushEnabled && subscription) {
      await api('push/unsubscribe',{endpoint:subscription.endpoint});
      await subscription.unsubscribe();
      syncedPushEndpoint=undefined;
      rememberPushOwner(null);
      pushEnabled=false;
      return;
    }
    if (!subscription) {
      const applicationServerKey=pushApplicationKey();
      subscription=await registration.pushManager.subscribe({userVisibleOnly:true,applicationServerKey});
    }
    await api('push/subscribe',{subscription:subscription.toJSON()});
    syncedPushEndpoint=subscription.endpoint;
    rememberPushOwner(state.user?.id);
    pushEnabled=true;
  } catch(error) {
    feedback.textContent=error.message||'Не удалось настроить уведомления.';
  } finally { button.disabled=false; updatePushButton(); }
}
let sessionRecovery;
let workspaceSessionVersion=0;
let chatReconnectDelay=1000;
function recoverWorkspaceSession() {
  if (sessionRecovery) return sessionRecovery;
  sessionRecovery=refresh().then(()=>{
    workspaceSessionVersion++;
    if (!state.user && accountWorkspace) {
      stopChatUpdates();
      syncChatEvents(null);
      render();
      notice.textContent='Сессия закончилась. Войдите снова, чтобы открыть чат.';
    }
    return !!state.user;
  }).catch(()=>false).finally(()=>{sessionRecovery=undefined;});
  return sessionRecovery;
}
function stopChatUpdates() {
  clearInterval(chatTimer);
}
const chatDrafts=new Map();
let draftOwner;
function syncChatEvents(user) {
  const owner=user?.id;
  if(owner!==draftOwner){ chatDrafts.clear(); draftOwner=owner; }
  if (owner===chatEventsOwner) return;
  chatEvents?.close();
  chatEvents=undefined;
  chatEventsOwner=owner;
  unreadSnapshot=undefined;
  if (!owner || !window.EventSource) return;
  const stream=new EventSource('/api/chat/events');
  chatEvents=stream;
  stream.addEventListener('open',()=>{chatReconnectDelay=1000;});
  stream.addEventListener('error',async()=>{
    if(chatEvents!==stream || stream.readyState!==EventSource.CLOSED)return;
    if(!state?.user)return;
    const restored=await recoverWorkspaceSession();
    if(restored && chatEvents===stream && state.user?.id===owner){
      const delay=chatReconnectDelay;
      chatReconnectDelay=Math.min(delay*2,60000);
      setTimeout(()=>{
        if(chatEvents!==stream || state.user?.id!==owner)return;
        chatEventsOwner=undefined;
        syncChatEvents(state.user);
      },delay);
    }
  });
  stream.addEventListener('chat',async()=>{
    await refreshNotifications();
    if (chatEventsOwner!==owner) return;
    const surface=view.querySelector('[data-chat-list], .chat-panel[data-chat-peer]:not([data-admin-athlete])');
    if (surface && !document.hidden) void updateChat(surface);
  });
}
function createSnow(){
  const layer=document.createElement('div');
  layer.className='sky-snow';
  layer.setAttribute('aria-hidden','true');
  for(let i=0;i<64;i++){
    const flake=document.createElement('i');
    const size=1.6+Math.random()*3.8;
    const duration=10+Math.random()*7+(6-size)*3;
    flake.style.cssText=`left:${Math.random()*100}%;width:${size}px;--drift:${Math.random()*96-48}px;animation-duration:${duration}s;animation-delay:-${Math.random()*duration}s;opacity:${.35+Math.random()*.6}`;
    layer.append(flake);
  }
  document.body.append(layer);
}
function setScenery(){
  if(!document.querySelector('.sky-snow'))createSnow();
  for(const name of ['snow','mountains']){
    let enabled=true;
    try{enabled=localStorage.getItem('tempo.'+name)!=='off'}catch{}
    document.documentElement.toggleAttribute('data-'+name,enabled);
  }
}
if(!adminSite&&accountWorkspace)setScenery();
document.addEventListener('change',e=>{
  if(!e.target.matches('[data-sky]'))return;
  try{localStorage.setItem('tempo.'+e.target.dataset.sky,e.target.checked?'on':'off')}catch{}
  document.documentElement.toggleAttribute('data-'+e.target.dataset.sky,e.target.checked);
});
function phoneWeekPage(){
  view.innerHTML=`<section class="app-home phone-week"><a class="button page-back" href="#activity">${backIcon} Активность</a>
    <article class="app-home-card"><h1>Шаги за неделю</h1>
    <div data-week-output aria-live="polite">Загружаем неделю…</div>
    <button class="button primary" data-week-load>Обновить данные</button>
    <button class="button" data-week-remove hidden>Удалить неделю с сайта</button></article>
    <article class="app-home-card"><h2>Как передать шаги</h2>
    <p>В приложении откройте «Активность» → «Шаги и калории» и нажмите «Передать шаги на сайт». Затем обновите данные здесь.</p>
    <input type="file" accept=".json,application/json" hidden>
    <button class="button" data-week-file>Открыть файл с телефона</button>
    <small>Файл JSON откроется только в этом окне, без загрузки на сервер.</small></article></section>`;
  const root=view.querySelector('.phone-week'),out=root.querySelector('[data-week-output]'),remove=root.querySelector('[data-week-remove]'),file=root.querySelector('input');
  let seq=0;
  function show(data,local=false){
    remove.hidden=local||!data;
    if(!data){out.textContent='Данных пока нет. Передайте их из приложения или откройте файл.';return}
    const day=new Date(data.day+'T12:00:00Z'),v=data.steps;
    if(!/^\d{4}-\d\d-\d\d$/.test(data.day)||!Number.isFinite(+day)||day.toISOString().slice(0,10)!==data.day||!Array.isArray(v)||v.length!==7||v.some(x=>x!==null&&(!Number.isInteger(x)||x<0||x>250000)))throw Error();
    const fmt=d=>d.toLocaleDateString('ru-RU',{timeZone:'UTC',day:'numeric',month:'short'});
    out.innerHTML='<small>'+(local?'Из файла':'Из приложения')+' · '+fmt(new Date(+day-6*86400000))+' – '+fmt(day)+'</small>'+v.map((x,i)=>'<div class="walk-day"><b>'+fmt(new Date(+day-(6-i)*86400000))+'</b><meter min="0" max="'+Math.max(1,...v)+'" value="'+(x||0)+'"></meter><span>'+(x===null?'Нет данных':x.toLocaleString('ru-RU')+' шагов')+'</span></div>').join('')+'<p>За неделю · '+v.reduce((a,b)=>a+(b||0),0).toLocaleString('ru-RU')+' шагов</p>';
    if(local&&Array.isArray(data.energy)&&data.energy.length===7&&data.energy.some(Number.isFinite)&&data.energy.every(x=>x===null||Number.isFinite(x)&&x>=0&&x<=100000))out.append('По данным телефона ≈ '+Math.round(data.energy.reduce((a,b)=>a+(b||0),0))+' ккал');
    else if(!local)out.append('Расход энергии смотрите на телефоне.');
  }
  async function load(clear=false){
    const id=++seq;
    remove.hidden=true;
    try{const r=await api('activity/week',clear?{clear:true}:undefined);if(seq!==id)return;remove.hidden=!r.week;show(r.week)}
    catch{if(seq===id)out.textContent='Не удалось получить данные. Повторите попытку или откройте файл.'}
  }
  root.querySelector('[data-week-load]').onclick=()=>load();
  remove.onclick=()=>{if(confirm('Удалить данные за неделю с сайта? На телефоне они останутся.'))load(true)};
  root.querySelector('[data-week-file]').onclick=()=>file.click();
  file.onchange=async()=>{const f=file.files[0];if(!f)return;const id=++seq;file.value='';remove.hidden=true;
    try{if(f.size>32768)throw Error();const data=JSON.parse(await f.text());if(id!==seq)return;
      if(data.format!=='tempo-steps-1'||data.owner!==String(state.user.id))throw Error();show(data,true)}
    catch{if(seq===id)out.textContent='Выберите файл недели из своего профиля «Свой темп».'}
  };
  load();
}

function activityHub(){
  const schedule=homeLink(menuIcons['calendar-days'],'Тренировки','Расписание и история','#cabinet');
  const progress=coachApp
    ? ''
    : homeLink(menuIcons['clipboard-list'],'Звёзды и задания','События и рейтинг','#rewards')+
      homeLink(rikoFox(12),'Игры и испытания','Кёрлинг и ещё 3 игры','#games');
  view.innerHTML=`<section class="trail"><h1>Активность</h1>
    ${coachApp?seasonCard('cool',16,'Тренировки','Статистика','Мои результаты','#statistics'):seasonCard('ice',13,'Звёзды и рейтинг','Путь недели','К заданиям','#trail/activity')}
    <article class="app-home-card grouped-home-links"><h2>Тренировки и прогресс</h2>${schedule}${homeLink(profileIcons.stats,'Шаги за неделю','Итоги недели с телефона','#steps')}${progress}</article>
  </section>`;
}

function pulseCard(stats){
  const day=new Intl.DateTimeFormat('ru-RU',{timeZone:'Europe/Moscow',day:'numeric',month:'long',year:'numeric'});
  const sessions=(state.bookings||[]).filter(b=>b.status==='confirmed'&&Number.isFinite(Date.parse(b.time)));
  const today=sessions.filter(b=>day.format(new Date(b.time))===day.format(new Date()));
  const cards=[
    ['Сегодня','Занятия',today.length,'Предстоит',stats.upcoming||0],
    ['Неделя','Посетители анкеты',stats.viewers||0,'Занятия',(stats.days||[]).reduce((a,d)=>a+Number(d.trainings||0),0)],
    ['Всего','Прошло',stats.past||0,'Запланировано',stats.upcoming||0]
  ];
  return `<article class="pulse-board" aria-label="Сводка активности">
  <div class="pulse-track">${cards.map(([name,a,x,b,y])=>`<div aria-label="${name}"><span>${a}<strong>${esc(String(x))}</strong></span><span>${b}<strong>${esc(String(y))}</strong></span></div>`).join('')}</div>
  <div class="pulse-tabs">${cards.map(([name],i)=>`<button type="button" aria-pressed="${!i}">${name}</button>`).join('')}</div></article>`;
}
let stopPulse;
function initPulse(panel){
  const box=panel.querySelector('.pulse-board'),track=box.firstElementChild,tabs=[...box.querySelectorAll('.pulse-tabs button')];
  let index=0,start,timer;
  function show(n){
    index=(n+tabs.length)%tabs.length;
    tabs.forEach((tab,i)=>{
      tab.setAttribute('aria-pressed',String(i===index));
      track.children[i].hidden=i!==index;
    });
    reset();
  }
  function reset(){
    clearTimeout(timer);
    if(!limitMotion&&!matchMedia('(prefers-reduced-motion: reduce)').matches)
      timer=setTimeout(()=>{if(!box.isConnected)return;if(document.hidden||box.matches(':has(:focus-visible)')||matchMedia('(hover:hover)').matches&&box.matches(':hover'))reset();else show(index+1)},5000);
  }
  stopPulse=()=>clearTimeout(timer);
  tabs.forEach((tab,i)=>tab.onclick=()=>show(i));
  track.onpointerdown=e=>{if(e.target.closest('button'))return;start=e.clientX;track.setPointerCapture(e.pointerId);clearTimeout(timer)};
  track.onpointercancel=()=>{start=null;reset()};
  track.onpointerup=e=>{if(start!=null&&Math.abs(start-e.clientX)>38)show(index+Math.sign(start-e.clientX));start=null;reset()};
  show(0);
}
const chatMelodies=[
  ['Мягкий звон','soft_chime','0,6'],['Две капли','two_drops','0,4'],['Короткий сигнал','notification','0,3'],
  ['Снежинки','snow','1,9'],['Рассвет','dawn','2,1'],['Маримба','wood','1,5'],['Северное сияние','aurora','2,4']
];
const soundKey=()=> 'tempo.tone.'+state.user.id;
function chosenTone(){
  const n=Number(localStorage.getItem(soundKey()));
  return chatMelodies[n]?n:0;
}
const player=new Audio();
function previewTone(i){
  player.pause();
  const key=chatMelodies[i][1];
  player.src=key==='notification'?'/chat-notification.mp3':'/chat_'+key+'.wav';
  return player.play();
}
function toneSettings(){
 return `<label class="settings-toggle"><span><strong>Звук сообщений</strong><small>Когда сайт открыт</small></span><input type="checkbox" role="switch" data-chat-audio ${localStorage.getItem(soundKey()+'.mute')==='1'?'':'checked'}></label>
 <button class="tone-picker" type="button">Мелодия в чате <b>${chatMelodies[chosenTone()][0]}</b></button>`;
}
function pickTone(trigger){
  const dialog=document.createElement('dialog');
  dialog.className='tone-sheet';
  dialog.setAttribute('aria-label','Мелодия в чате');
  dialog.innerHTML=`<form method="dialog"><h2>Мелодия в чате</h2><p>Коснитесь, чтобы послушать</p>
  ${chatMelodies.map(([name,key,t],i)=>`<label><i aria-hidden="true"></i>${name}<small>${t} с</small><input type="radio" name="melody" value="${i}" ${i===chosenTone()?'checked':''}></label>`).join('')}
  <output></output><footer><button type="button">Отмена</button><button class="primary" value="save">Сохранить</button></footer></form>`;
  document.body.append(dialog);
  const form=dialog.firstElementChild;
  form.onsubmit=e=>{e.preventDefault();e.stopPropagation();dialog.close('save')};
  form.querySelector('button').onclick=()=>dialog.close();
  form.onclick=e=>{
    if(e.target.name!=='melody')return;
    dialog.querySelector('output').textContent='';
    previewTone(+e.target.value).catch(err=>{if(err.name!=='AbortError')dialog.querySelector('output').textContent='Не удалось воспроизвести звук'});
  };
  dialog.onclose=()=>{
    player.pause();
    if(dialog.returnValue==='save'){
      localStorage.setItem(soundKey(),form.elements.melody.value);
      trigger.querySelector('b').textContent=chatMelodies[chosenTone()][0];
    }
    dialog.remove();
  };
  dialog.showModal();
}
document.addEventListener('change',e=>{
  if(!e.target.matches('[data-chat-audio]'))return;
  localStorage.setItem(soundKey()+'.mute',e.target.checked?'0':'1');
  if(!e.target.checked)player.pause();
});
document.addEventListener('click',e=>{
  const picker=e.target.closest('.tone-picker');
  if(picker)pickTone(picker);
});

function playMessageSound(){
  if(document.hidden||!state.user||localStorage.getItem(soundKey()+'.mute')==='1')return;
  return previewTone(chosenTone()).catch(()=>false);
}
const chatPreviewTime=new Intl.DateTimeFormat('ru-RU',{hour:'2-digit',minute:'2-digit',timeZone:'Europe/Moscow'});
const chatPreviewDay=new Intl.DateTimeFormat('ru-RU',{day:'numeric',month:'short',timeZone:'Europe/Moscow'});
const chatThreadDay=new Intl.DateTimeFormat('ru-RU',{day:'numeric',month:'long',year:'numeric',timeZone:'Europe/Moscow'});
function athleteAvatarFallback() {
  return `<picture class="athlete-avatar-fallback"><source media="(prefers-reduced-motion: reduce)" srcset="/athlete-avatar-still.webp">
    <img src="/athlete-avatar.webp" alt="" width="128" height="128"></picture>`;
}
function chatAvatar(peer) {
  if (peer.id==='support') return '<span class="chat-avatar support-avatar"><img src="/support-icon.webp" alt=""></span>';
  return `<span class="chat-avatar" aria-hidden="true">${coachApp && !peer.hasPhoto?athleteAvatarFallback():'<span class="chat-avatar-shape"></span>'}${peer.hasPhoto?
    `<img src="/api/chat/photo?peer=${encodeURIComponent(peer.id)}" alt="" loading="lazy">`:''}</span>`;
}
document.addEventListener('error',event=>{
  if (event.target instanceof HTMLImageElement && event.target.parentElement?.matches('.chat-avatar')) {
    if (coachApp) event.target.parentElement.innerHTML=athleteAvatarFallback();
    else event.target.remove();
  }
},true);
const supportContact={id:'support',name:'Поддержка'};
function openChatPage(peer) {
  const origin=history.state?.chatOrigin;
  const previous=typeof origin==='string' && /^#(trainer|catalog|home|request|requests|search|profile|settings|book)(\/|$)/.test(origin) ? origin : '';
  const support=peer===supportContact.id;
  if (peer && !support && !/^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/i.test(peer)) {
    view.innerHTML='<article><h1>Диалог не найден</h1><a class="button" href="#chats">К списку чатов</a></article>';
    return;
  }
  if (peer) setWorkspaceDockVisible(false);
  view.innerHTML = peer ? `<section class="chat-panel" data-chat-peer="${esc(peer)}">
    <header class="chat-header"><a href="${esc(previous||'#chats')}" class="button chat-back" aria-label="${previous.startsWith('#trainer/')?'К анкете тренера':previous?'Назад':'К списку чатов'}">${backIcon}</a>
    <button type="button" class="chat-peer-heading" data-open-chat-profile aria-label="Открыть профиль собеседника"><span data-chat-avatar>${support?chatAvatar(supportContact):''}</span><span class="chat-peer-copy"><strong data-chat-name>${support?'Поддержка':'Диалог'}</strong><span class="muted" data-chat-presence></span></span></button>
    ${!support&&state.user.role==='athlete'&&state.coaches?.some(c=>c.id===peer)?`<a class="button chat-book" href="#book/${peer}/chat" aria-label="Записаться на тренировку"><span aria-hidden="true">${menuIcons['calendar-days']}</span><span class="chat-book-tip" aria-hidden="true">Записаться</span></a>`:''}
    </header>
    <div class="chat-messages" data-chat-messages role="log" aria-label="Сообщения" tabindex="0"><p class="muted chat-empty">Загружаем переписку…</p></div>
    <p class="muted" data-chat-status role="status"></p>
    <form data-form="chat-message" class="chat-compose"><textarea aria-label="Сообщение" name="text" rows="1" maxlength="1500" placeholder="Напишите сообщение…" enterkeyhint="send" required disabled>${support&&page()[2]==='delete-account'?'Прошу удалить мой аккаунт и связанные с ним данные.':''}</textarea>
    <button class="primary" aria-label="Отправить сообщение" disabled><span aria-hidden="true"><svg width="22" height="22" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.1" stroke-linecap="round" stroke-linejoin="round"><path d="M12 20V4m-7 7 7-7 7 7"/></svg></span><span class="chat-send-label">Отправить</span></button></form></section>`
    : `<section class="chat-inbox"><h1>Сообщения</h1><div class="chat-list">
      <a class="chat-preview support-pinned" href="#chat/support">${chatAvatar(supportContact)}<span class="chat-preview-copy"><strong>Поддержка</strong><small>Обращения и уведомления</small></span><span class="chat-preview-meta"><span class="support-pin">Закреплён</span><span class="chat-unread" data-support-unread hidden></span></span></a>
      <div class="dialog-tools" hidden>
        <input type="search" placeholder="Имя или последнее сообщение" aria-label="Поиск по имени или последнему сообщению">
        <label><input type="checkbox"> Непрочитанные <span data-count></span></label>
      </div>
      <div data-chat-list aria-label="Другие диалоги"><p class="muted chat-empty">Загружаем чаты…</p></div></div><p data-chat-status class="muted" role="status"></p></section>`;
  if(peer && previous) view.querySelector('.chat-back').onclick=event=>{
    if(event.button!==0 || event.ctrlKey || event.metaKey || event.shiftKey || event.altKey)return;
    event.preventDefault();
    history.back();
  };
  const surface=view.querySelector(peer?'[data-chat-peer]':'[data-chat-list]');
  if (peer) {
    mountChatProfile(surface, support);
    const form=surface.querySelector('form');
    const field=form.elements.text;
    const preset=!!field.value;
    if (!preset) field.value=chatDrafts.get(peer)?.text||'';
    field.addEventListener('input',()=>{
      if (!preset) {
        if(field.value.trim()) chatDrafts.set(peer,{text:field.value});
        else chatDrafts.delete(peer);
      }
      syncChatComposer(form);
    });
    field.addEventListener('keydown',event=>{
      if (!enterToSend || event.key!=='Enter' || event.shiftKey || event.altKey || event.ctrlKey || event.metaKey ||
          event.isComposing || event.keyCode===229) return;
      event.preventDefault();
      if (!event.repeat && !form.querySelector('button').disabled) form.requestSubmit();
    });
  }
  if (!peer) {
    const tools=view.querySelector('.dialog-tools');
    tools.oninput=()=>renderChatList(surface,chatListCache?.items||[]);
  }
  if (!peer && chatListCache?.userId===state.user.id && chatListCache.items) renderChatList(surface,chatListCache.items);
  void updateChat(surface);
  chatTimer=window.setInterval(()=>{if (!document.hidden) void updateChat(surface);},12000);
}
const chatProfileData=new WeakMap();
function mountChatProfile(surface,support) {
  const dialog=document.createElement('dialog');
  dialog.className='chat-contact-dialog';
  dialog.setAttribute('aria-labelledby','chat-contact-title');
  dialog.innerHTML=`<form method="dialog" class="row"><strong id="chat-contact-title">Собеседник</strong>
    <button aria-label="Закрыть профиль">✕</button></form>
    <div data-contact-details></div>
    <div class="location-tools contact-actions">
      <button type="button" data-contact-block hidden></button>
      <button type="button" data-open-contact-report aria-expanded="false" hidden>Пожаловаться</button>
    </div>
    <section class="contact-report" data-contact-report hidden>
      <h3>Жалоба на собеседника</h3><p class="muted">Обращение увидит команда поддержки.</p>
      <form data-contact-report-form>
        <label>Причина<select name="reason" required><option value="">Выберите причину</option><option>Оскорбления</option><option>Спам</option><option>Мошенничество</option><option>Другое</option></select></label>
        <label>Что произошло?<textarea name="text" required maxlength="1400" rows="3" placeholder="Опишите ситуацию"></textarea></label>
        <div class="location-tools"><button type="submit" class="primary">Отправить жалобу</button><button type="button" data-cancel-contact-report>Отмена</button></div>
      </form>
    </section><p data-contact-status role="status"></p>`;
  surface.append(dialog);
  const details=dialog.querySelector('[data-contact-details]');
  const block=dialog.querySelector('[data-contact-block]');
  const report=dialog.querySelector('[data-contact-report]');
  const status=dialog.querySelector('[data-contact-status]');
  const reportToggle=dialog.querySelector('[data-open-contact-report]');
  const reportForm=report.querySelector('form');
  const showReport=visible=>{
    report.hidden=!visible;
    reportToggle.setAttribute('aria-expanded',String(visible));
    if (visible) reportForm.elements.reason.focus();
  };
  reportToggle.addEventListener('click',()=>{ status.textContent=''; showReport(report.hidden); });
  dialog.querySelector('[data-cancel-contact-report]').addEventListener('click',()=>{
    showReport(false);
    reportToggle.focus();
  });
  const open=surface.querySelector('[data-open-chat-profile]');
  open.disabled=!support;
  const refresh=()=>{
    const data=chatProfileData.get(surface);
    if (!data) return;
    block.textContent=data.blockedByYou?'Разблокировать':'Заблокировать';
    reportToggle.hidden=!data.canReport;
    if (!data.canReport) showReport(false);
  };
  open.addEventListener('click',()=>{
    const data=chatProfileData.get(surface);
    const contact=support?supportContact:data?.peer;
    if (!contact) return;
    const created=new Date(contact.createdAt||NaN);
    details.innerHTML=`${chatAvatar(contact)}<h2>${esc(contact.fullName||contact.name)}</h2>`+(support?
      '<p>Официальный чат поддержки «Свой темп».</p>':
      `<p><strong>ID профиля</strong><br>${esc(contact.profileNumber??"—")}</p><p><strong>Дата регистрации</strong><br>${Number.isNaN(created.getTime())?'Не указана':new Intl.DateTimeFormat('ru-RU',{dateStyle:'long',timeZone:'Europe/Moscow'}).format(created)}</p>`);
    block.hidden=support;
    status.textContent='';
    showReport(false);
    refresh();
    dialog.showModal();
  });
  block.addEventListener('click',async()=>{
    block.disabled=true;
    try {
      const current=chatProfileData.get(surface);
      await api('chat/block',{peer:surface.dataset.chatPeer,blocked:!current.blockedByYou});
      await updateChat(surface);
      refresh();
      status.textContent=current.blockedByYou?'Собеседник разблокирован.':'Собеседник заблокирован.';
    } catch (error) { status.textContent=error.message; }
    finally { block.disabled=false; }
  });
  dialog.addEventListener('submit',event=>{
    event.stopPropagation();
    const form=event.target;
    if (!form.hasAttribute('data-contact-report-form')) return;
    event.preventDefault();
    const button=form.querySelector('button');
    if (button.disabled || !form.elements.text.value.trim()) return;
    button.disabled=true;
    form.dataset.reportId ||= crypto.randomUUID();
    void api('support',{id:form.dataset.reportId,subjectId:surface.dataset.chatPeer,
      text:`Жалоба: ${form.elements.reason.value}\n${form.elements.text.value.trim()}`})
      .then(()=>{form.reset(); delete form.dataset.reportId; showReport(false); reportToggle.focus(); status.textContent='Жалоба отправлена. Ответ появится в чате поддержки.';})
      .catch(error=>{status.textContent=error.message;})
      .finally(()=>{button.disabled=false;});
  });
}
function syncChatComposer(form) {
  const field=form.elements.text;
  field.style.height='auto';
  field.style.height=`${field.scrollHeight + field.offsetHeight - field.clientHeight}px`;
  form.querySelector('button').disabled=field.disabled || !!form.dataset.sending || !field.value.trim();
}
const chatUpdates=new WeakSet();
const queuedChatUpdates=new WeakSet();
// Keep previews in memory for this signed-in account.
let chatListCache;
function loadChatList() {
  const userId=state.user.id;
  if (chatListCache?.userId!==userId) chatListCache={userId};
  const cache=chatListCache;
  if (!cache.pending) {
    cache.pending=api('chats').then(items=>{
      if(!Array.isArray(items))throw Error('Не удалось загрузить список чатов. Повторим автоматически.');
      items=items.filter(item=>item?.peer?.id && item.last && Number.isFinite(+new Date(item.last.time)));
      cache.items=items;
      return items;
    }).catch(error=>{
      if ((error.status===401 || error.status===403) && chatListCache===cache) chatListCache=undefined;
      throw error;
    }).finally(()=>{ cache.pending=undefined; });
  }
  return cache.pending;
}

function renderChatList(surface,data) {
  const focused=document.activeElement?.getAttribute('href');
  const today=chatPreviewDay.format(Date.now());
  const tools=surface.previousElementSibling;
  const normalize=value=>value.toLowerCase().replaceAll('ё','е').trim();
  const query=normalize(tools.querySelector('input[type=search]').value);
  const unreadOnly=tools.querySelector('input[type=checkbox]').checked;
  tools.hidden=!data.length && !query && !unreadOnly;
  tools.querySelector('[data-count]').textContent=data.filter(item=>item.unread>0).length;
  const matches=data.filter(({peer,last,unread})=>(!unreadOnly||unread>0) &&
    normalize([peer.name,last.text,chatDrafts.get(peer.id)?.text].join(' ')).includes(query));
  const html=matches.map(({peer,last,unread})=>`<a class="chat-preview${unread?' unread':''}" href="#chat/${encodeURIComponent(peer.id)}">
    ${chatAvatar(peer)}<span class="chat-preview-copy"><strong>${esc(peer.name)}</strong><small>${chatDrafts.has(peer.id)?'<b>Черновик</b> · '+esc(chatDrafts.get(peer.id).text):(last.sender===state.user.id?'Вы: ':'')+esc(last.text)}</small></span>
    <span class="chat-preview-meta"><time datetime="${new Date(last.time).toISOString()}">${chatPreviewDay.format(last.time)===today?chatPreviewTime.format(last.time):chatPreviewDay.format(last.time)}</time>
    ${unread?`<span class="chat-unread" aria-label="Непрочитанных: ${unread}">${unread}</span>`:''}</span></a>`).join('')
    || `<p class="muted chat-empty" role="status">${query?'Ничего не найдено. Измените запрос.':unreadOnly?'Все диалоги прочитаны.':'Диалогов пока нет.'}</p>`;
  if (surface.dataset.content!==html) {
    const keepFocus=surface.contains(document.activeElement);
    surface.innerHTML=html;
    surface.dataset.content=html;
    if (keepFocus) [...surface.querySelectorAll('a')].find(link=>link.getAttribute('href')===focused)?.focus({preventScroll:true});
  }
}
async function updateChat(surface) {
  if (!surface.isConnected || surface.dataset.chatClosed) return;
  if (chatUpdates.has(surface)) { queuedChatUpdates.add(surface); return; }
  chatUpdates.add(surface);
  const peer=surface.dataset.chatPeer;
  const support=peer===supportContact.id;
  try {
    const data=await (peer?api(support?'support':'chat?peer='+encodeURIComponent(peer)):loadChatList());
    if (!surface.isConnected) return;
    if (!peer) {
      renderChatList(surface,data);
    } else {
      if (!support) {
        chatProfileData.set(surface,data);
        surface.querySelector('[data-open-chat-profile]').disabled=false;
        surface.querySelector('[data-chat-name]').textContent=data.peer.name;
        const avatar=surface.querySelector('[data-chat-avatar]');
        const avatarMarkup=chatAvatar(data.peer);
        if (avatar.dataset.content!==avatarMarkup) {
          avatar.innerHTML=avatarMarkup;
          avatar.dataset.content=avatarMarkup;
        }
        if (!coachApp) surface.querySelector('[data-chat-presence]').textContent=presenceLabel(data.peer.lastSeen);
      }
      const messages=surface.querySelector('[data-chat-messages]');
      let previousDay='';
      let html=data.messages.map(message=>{
        const own=message.sender===state.user.id;
        const supportMessage=message.sender==='admin' || message.sender==='support';
        const day=message.time?chatThreadDay.format(message.time):'';
        const separator=day && day!==previousDay?`<div class="chat-day"><span>${day}</span></div>`:'';
        if (day) previousDay=day;
        return `${separator}<div class="chat-line${own?' own':''}">${own?'':chatAvatar(support||supportMessage?supportContact:data.peer)}<div class="chat-message${own?' own':''}">${supportMessage?`<strong class="support-notice-label">${message.sender==='admin'?'Администратор':'Поддержка'}</strong>`:''}${message.notice&&!supportMessage?'<strong class="support-notice-label">Уведомление</strong>':''}${message.training?chatTrainingCard(message,peer):`<p>${esc(message.text)}</p>`}
          ${message.subjectId?`<small> ID пользователя: ${esc(message.subjectNumber??message.subjectId)}</small>`:''}
          ${message.time?`<small class="chat-message-meta">${chatPreviewTime.format(message.time)}${own?` <span class="chat-receipt" role="img" aria-label="${message.readAt?'Прочитано':'Отправлено'}" title="${message.readAt?'Прочитано':'Отправлено'}"><svg viewBox="0 0 20 16" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="m2 8 3 3 7-7"/>${message.readAt?'<path d="m9 10 1 1 7-7"/>':''}</svg></span>`:''}</small>`:''}</div></div>`;
      }).join('') || `<p class="muted chat-empty">${support?'Напишите, чем вам помочь.':'Сообщений пока нет. Напишите первым.'}</p>`;
      const visits=data.visits||[];
      const enlarged=surface.querySelector('dialog[data-training-qr]');
      if(enlarged && !visits.some(visit=>String(visit.id)===enlarged.dataset.trainingQr && visit.qr))enlarged.close();
      if(support && visits.length) {
        if(!data.messages.length)html='';
        html+=visits.map(visit=>{
          const phone=String(visit.coachPhone||'');
          const dial=phone.replace(/[^+0-9]/g,'');
          const qr=visit.qr?`<button type="button" class="training-qr-preview" data-show-training-qr="${esc(visit.id)}" aria-label="Увеличить QR-код"><img alt="" src="data:image/png;base64,${esc(visit.qr)}"></button><small>Покажите QR-код тренеру</small>`:'';
          const progress=visit.checked
            ? `<p class="training-check-in" role="status">QR-код отсканирован${visit.finished?'':'. Приятной тренировки!'}</p><div class="training-card-actions">${lessonActions(visit)}</div>`
            : qr || (visit.qrPending?'<small>QR-код появится за 5 минут до начала тренировки.</small>':'<small>QR-код сейчас недоступен.</small>');
          return `<section class="visit-card support-training-card"><h3>Тренировка с тренером</h3><strong>${esc(visit.coachName)}</strong><time datetime="${esc(visit.time)}">${esc(date(visit.time))}</time>
            ${dial?`<a href="tel:${esc(dial)}">${esc(phone)}</a>`:'<small>Номер тренера пока недоступен</small>'}${progress}</section>`;
        }).join('');
      } else {
      html+=(data.visits||[]).map(v=>`<section class="visit-card"><strong>${date(v.time)}</strong>${v.checked?lessonActions(v):v.qrPending?`<small>${state.user.role==='coach'?'Сканирование будет доступно':'QR-код появится'} за 5 минут до начала тренировки.</small>`:v.qr?`<button type="button" class="training-qr-preview" data-show-training-qr="${esc(v.id)}" aria-label="Увеличить QR-код"><img alt="QR-код посещения" src="data:image/png;base64,${esc(v.qr)}"></button>Покажите код тренеру`:state.user.role==='coach'?`<button type="button" data-scan="${esc(v.id)}">Сканировать QR-код</button>`:'<small>QR-код сейчас недоступен.</small>'}</section>`).join('');
      }

      if (messages.dataset.content!==html) {
        const stick=!messages.dataset.content || messages.scrollHeight-messages.scrollTop-messages.clientHeight<60;
        messages.innerHTML=html;
        messages.dataset.content=html;
        if (stick) messages.scrollTop=messages.scrollHeight;
      }
      const form=surface.querySelector('form');
      const canSend=support || data.canSend!==false;
      form.elements.text.disabled=!canSend;
      form.elements.text.placeholder=canSend?'Напишите сообщение…':'Отправка сообщений недоступна';
      syncChatComposer(form);
      const incoming=data.messages.findLast(message=>message.sender!==state.user.id && !message.readAt);
      if (support && data.unreadNoticeIds?.length && !document.hidden && messages.scrollHeight-messages.scrollTop-messages.clientHeight<60) {
        await api('notifications/read',{ids:data.unreadNoticeIds});
        void refreshNotifications();
      }
      if (!support && incoming && !document.hidden && messages.scrollHeight-messages.scrollTop-messages.clientHeight<60) {
        await api('chat/read',{peer,through:incoming.id});
        if (chatListCache?.userId===state.user?.id) chatListCache=undefined;
        const list=view.querySelector('[data-chat-list]');
        if (list) void updateChat(list);
        void refreshNotifications();
      }
    }
    const status=view.querySelector('[data-chat-status]');
    if (surface.isConnected && status.dataset.loadError) { status.textContent=''; delete status.dataset.loadError; }
  } catch(error) {
    if (surface.isConnected) {
      const status=view.querySelector('[data-chat-status]');
      status.dataset.loadError='true';
      status.textContent=error.message;
      if(!peer && !surface.dataset.content)surface.replaceChildren();
      if ([401,403,404].includes(error.status)) {
        surface.dataset.chatClosed='true';
        stopChatUpdates();
        const history=surface.querySelector('[data-chat-messages]') || surface;
        history.replaceChildren();
        const field=surface.querySelector('textarea');
        if (field) { field.disabled=true; syncChatComposer(field.form); }
        if (peer && surface.isConnected && error.status!==401) {
          view.innerHTML=`<article><h1>Диалог недоступен</h1><p>${esc(error.message)}</p><a class="button" href="#chats">К списку чатов</a></article>`;
          setWorkspaceDockVisible(true);
        }
      }
    }
  } finally {
    chatUpdates.delete(surface);
    if (queuedChatUpdates.delete(surface)) void updateChat(surface);
  }
}
function reviewPanel() {
  const {status,text} = state.review || {};
  const labels={pending:'На проверке',approved:'Опубликована',changes:'Нужны исправления',rejected:'Заявка отклонена',archived:'Анкета в архиве'};
  if (!labels[status]) return '';
  return `<section class="review-status"><strong>${labels[status]}</strong>
    <p>${status==='approved'?'Анкета видна спортсменам.':['changes','rejected'].includes(status)?esc(text):status==='archived'?'Анкета скрыта из поиска.':'Анкета появится в поиске после одобрения.'}</p></section>`;
}
const workspaceDock=document.createElement('nav');
let dockStart;
workspaceDock.addEventListener('touchstart',e=>{dockStart=e.touches.length===1?e.touches[0]:null},{passive:true});
workspaceDock.addEventListener('touchend',e=>{
  if(!dockStart||adminSite)return;
  const dx=e.changedTouches[0].clientX-dockStart.clientX,dy=e.changedTouches[0].clientY-dockStart.clientY;
  dockStart=null;
  if(Math.abs(dx)<42||Math.abs(dx)<Math.abs(dy)*1.5)return;
  const links=[...workspaceDock.querySelectorAll('a')],index=links.findIndex(a=>a.hasAttribute('aria-current'));
  if(index<0)return;
  if(e.cancelable)e.preventDefault();
  links[index-Math.sign(dx)]?.click();
},{passive:false});
workspaceDock.addEventListener('touchcancel',()=>{dockStart=null},{passive:true});
workspaceDock.addEventListener('click',event=>{
  const link=event.target.closest('a[aria-current]');
  if(!link||adminSite||event.metaKey||event.ctrlKey||event.shiftKey||event.altKey||
      link.hash!==(location.hash||'#home'))return;
  event.preventDefault();
  view.closest('main').scrollTo({top:0,behavior:limitMotion||reducedMotion.matches?'instant':'smooth'});
});
workspaceDock.className='workspace-dock';
workspaceDock.setAttribute('aria-label','Главная навигация кабинета');
workspaceDock.hidden=true;
document.body.append(workspaceDock);
function setWorkspaceDockVisible(visible) {
  workspaceDock.hidden=!visible;
  document.body.toggleAttribute('data-workspace-dock',visible);
}
/* Lucide icons · https://lucide.dev
ISC License

Copyright (c) 2026 Lucide Icons and Contributors

Permission to use, copy, modify, and/or distribute this software for any
purpose with or without fee is hereby granted, provided that the above
copyright notice and this permission notice appear in all copies.

THE SOFTWARE IS PROVIDED "AS IS" AND THE AUTHOR DISCLAIMS ALL WARRANTIES
WITH REGARD TO THIS SOFTWARE INCLUDING ALL IMPLIED WARRANTIES OF
MERCHANTABILITY AND FITNESS. IN NO EVENT SHALL THE AUTHOR BE LIABLE FOR
ANY SPECIAL, DIRECT, INDIRECT, OR CONSEQUENTIAL DAMAGES OR ANY DAMAGES
WHATSOEVER RESULTING FROM LOSS OF USE, DATA OR PROFITS, WHETHER IN AN
ACTION OF CONTRACT, NEGLIGENCE OR OTHER TORTIOUS ACTION, ARISING OUT OF
OR IN CONNECTION WITH THE USE OR PERFORMANCE OF THIS SOFTWARE.
*/
const menuIcons={
  'calendar-days': `<svg class="drawer-icon" aria-hidden="true" focusable="false" xmlns="http://www.w3.org/2000/svg" width="24" height="24" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" > <path d="M8 2v3" /> <path d="M16 2v3" /> <rect x="3" y="3" width="18" height="18" rx="2" /> <path d="M3 9h18" /> <path d="M8 13h.01" /> <path d="M12 13h.01" /> <path d="M16 13h.01" /> <path d="M8 17h.01" /> <path d="M12 17h.01" /> <path d="M16 17h.01" /> </svg>`,
  'clipboard-list': `<svg class="drawer-icon" aria-hidden="true" focusable="false" xmlns="http://www.w3.org/2000/svg" width="24" height="24" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" > <rect width="8" height="4" x="8" y="2" rx="1" ry="1" /> <path d="M16 4h2a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2h2" /> <path d="M12 11h4" /> <path d="M12 16h4" /> <path d="M8 11h.01" /> <path d="M8 16h.01" /> </svg>`,
  'life-buoy': `<svg class="drawer-icon" aria-hidden="true" focusable="false" xmlns="http://www.w3.org/2000/svg" width="24" height="24" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" > <circle cx="12" cy="12" r="10" /> <path d="m4.93 4.93 4.24 4.24" /> <path d="m14.83 9.17 4.24-4.24" /> <path d="m14.83 14.83 4.24 4.24" /> <path d="m9.17 14.83-4.24 4.24" /> <circle cx="12" cy="12" r="4" /> </svg>`,
  'menu': `<svg class="drawer-icon" aria-hidden="true" focusable="false" xmlns="http://www.w3.org/2000/svg" width="24" height="24" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" > <path d="M4 5h16" /> <path d="M4 12h16" /> <path d="M4 19h16" /> </svg>`,
  'pencil': `<svg class="drawer-icon" aria-hidden="true" focusable="false" xmlns="http://www.w3.org/2000/svg" width="24" height="24" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" > <path d="M21.174 6.812a1 1 0 0 0-3.986-3.987L3.842 16.174a2 2 0 0 0-.5.83l-1.321 4.352a.5.5 0 0 0 .623.622l4.353-1.32a2 2 0 0 0 .83-.497z" /> <path d="m15 5 4 4" /> </svg>`,
  'search': `<svg class="drawer-icon" aria-hidden="true" focusable="false" xmlns="http://www.w3.org/2000/svg" width="24" height="24" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" > <path d="m21 21-4.34-4.34" /> <circle cx="11" cy="11" r="8" /> </svg>`,
  'users': `<svg class="drawer-icon" aria-hidden="true" focusable="false" xmlns="http://www.w3.org/2000/svg" width="24" height="24" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" > <path d="M16 21v-2a4 4 0 0 0-4-4H6a4 4 0 0 0-4 4v2" /> <path d="M16 3.128a4 4 0 0 1 0 7.744" /> <path d="M22 21v-2a4 4 0 0 0-3-3.87" /> <circle cx="9" cy="7" r="4" /> </svg>`,
  'x': `<svg class="drawer-icon" aria-hidden="true" focusable="false" xmlns="http://www.w3.org/2000/svg" width="24" height="24" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" > <path d="M18 6 6 18" /> <path d="m6 6 12 12" /> </svg>`,
};
const dockIcon=paths=>`<svg class="dock-icon" aria-hidden="true" focusable="false" width="24" height="24" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">${paths}</svg>`;
const workspaceIcons={
  home:dockIcon('<path d="m3 10 9-8 9 8v9a2 2 0 0 1-2 2h-4v-8H9v8H5a2 2 0 0 1-2-2z"/>'),
  activity:dockIcon('<path d="M5 20v-7M12 20V4M19 20V9"/>'),
  chats:dockIcon('<path d="M3 21V6a3 3 0 0 1 3-3h12a3 3 0 0 1 3 3v9a3 3 0 0 1-3 3H7zM8 9h8M8 13h5"/>'),
  profile:dockIcon('<circle cx="12" cy="7" r="4"/><path d="M4 21a8 8 0 0 1 16 0"/>'),
  settings:dockIcon('<path d="M3 5h3m4 0h11M3 12h11m4 0h3M3 19h5m4 0h9"/><circle cx="8" cy="5" r="2"/><circle cx="16" cy="12" r="2"/><circle cx="10" cy="19" r="2"/>')
};
function workspaceNav(route) {
  if (adminSite && state.isAdmin) {
    delete workspaceDock.dataset.items;
    const active=['chat','chats'].includes(route)?'chats':route==='support'?'support':
      route==='reviews'?'reviews':route==='users'?'users':'overview';
    const sections=[
      ['overview','Обзор',workspaceIcons.home],
      ['reviews','Модерация',menuIcons['clipboard-list']],
      ['users','Пользователи',menuIcons.users],
      ['chats','Чаты',workspaceIcons.chats],
      ['support','Поддержка',menuIcons['life-buoy']]
    ];
    workspaceDock.setAttribute('aria-label','Разделы админки');
    workspaceDock.innerHTML=`<a class="admin-dock-brand" href="#overview"><span class="brand-mark" aria-hidden="true"><i></i><i></i><i></i></span><span><strong>Свой темп</strong><small>Администрирование</small></span></a>
      ${sections.map(([id,label,icon])=>`<a href="${id==='home' && !coachApp ? workspaceUrl : '#'+id}" ${active===id?'aria-current="page"':''}>${icon}<span>${label}</span></a>`).join('')}
      <button class="admin-dock-exit" type="button" data-logout>Выйти из админки</button>`;
    return '<button type="button" class="admin-header-exit" data-logout>Выйти</button>';
  }
  const active=['chat','chats'].includes(route)?'chats':route==='settings'?'settings':['profile','edit-profile'].includes(route)?'profile':'home';
  const activity=['steps','activity','statistics','rewards','trail','slope','ranking','games','events'].includes(route);
  workspaceDock.dataset.items='5';
  workspaceDock.innerHTML=[['home','Главная'],['activity','Активность'],['chats','Чаты'],['profile','Профиль'],['settings','Настройки']].map(([id,label])=>
    `<a aria-label="${label}" href="#${id}" ${(activity?'activity':active)===id?'aria-current="page"':''}>${workspaceIcons[id]}
      <span>${label}</span>${id==='chats'?'<span data-unread-badge hidden></span>':''}</a>`).join('');
  return '';
}
const accountProviderIcons={
  google: `<svg aria-hidden="true" focusable="false" width="118px" height="120px" viewBox="0 0 118 120" version="1.1" xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink">
    <!-- Generator: Sketch 3.6 (26304) - http://www.bohemiancoding.com/sketch -->
    <title>google_buttn</title>
    <desc>Created with Sketch.</desc>
    <defs></defs>
    <g id="Page-1" stroke="none" stroke-width="1" fill="none" fill-rule="evenodd">
        <g id="Artboard-1" transform="translate(-332.000000, -639.000000)">
            <g id="google_buttn" transform="translate(332.000000, 639.000000)">
                <g id="logo_googleg_48dp">
                    <path d="M117.6,61.3636364 C117.6,57.1090909 117.218182,53.0181818 116.509091,49.0909091 L60,49.0909091 L60,72.3 L92.2909091,72.3 C90.9,79.8 86.6727273,86.1545455 80.3181818,90.4090909 L80.3181818,105.463636 L99.7090909,105.463636 C111.054545,95.0181818 117.6,79.6363636 117.6,61.3636364 L117.6,61.3636364 Z" id="Shape" fill="#4285F4"></path>
                    <path d="M60,120 C76.2,120 89.7818182,114.627273 99.7090909,105.463636 L80.3181818,90.4090909 C74.9454545,94.0090909 68.0727273,96.1363636 60,96.1363636 C44.3727273,96.1363636 31.1454545,85.5818182 26.4272727,71.4 L6.38181818,71.4 L6.38181818,86.9454545 C16.2545455,106.554545 36.5454545,120 60,120 L60,120 Z" id="Shape" fill="#34A853"></path>
                    <path d="M26.4272727,71.4 C25.2272727,67.8 24.5454545,63.9545455 24.5454545,60 C24.5454545,56.0454545 25.2272727,52.2 26.4272727,48.6 L26.4272727,33.0545455 L6.38181818,33.0545455 C2.31818182,41.1545455 0,50.3181818 0,60 C0,69.6818182 2.31818182,78.8454545 6.38181818,86.9454545 L26.4272727,71.4 L26.4272727,71.4 Z" id="Shape" fill="#FBBC05"></path>
                    <path d="M60,23.8636364 C68.8090909,23.8636364 76.7181818,26.8909091 82.9363636,32.8363636 L100.145455,15.6272727 C89.7545455,5.94545455 76.1727273,0 60,0 C36.5454545,0 16.2545455,13.4454545 6.38181818,33.0545455 L26.4272727,48.6 C31.1454545,34.4181818 44.3727273,23.8636364 60,23.8636364 L60,23.8636364 Z" id="Shape" fill="#EA4335"></path>
                    <path d="M0,0 L120,0 L120,120 L0,120 L0,0 Z" id="Shape"></path>
                </g>
            </g>
        </g>
    </g>
</svg>`,
};
function signInMethods(account) {
  const google=account.identities?.find(item=>item.provider==='google');
  const email=(account.emailVerified && account.email) || account.emails?.[0];
  return `<h2>Способы входа</h2><div class="profile-sign-in-grid">
    <div class="profile-sign-in-card" data-connected="${!!google}">${accountProviderIcons.google}<div><strong>Google</strong>
      <small>${google?'Подключён':'Не подключён'}</small>
      ${google?.email?`<span>${esc(google.email)}</span>`:''}</div></div>
    <div class="profile-sign-in-card" data-connected="${!!email}"><svg class="profile-email-icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><rect x="3" y="5" width="18" height="14" rx="2"/><path d="m4 7 8 6 8-6"/></svg><div><strong>Код на почту</strong>
      <small>${email?'Доступен':'Нет подтверждённой почты'}</small>
      ${email?`<span>${esc(email)}</span>`:''}</div></div>
  </div>`;
}

let signInAccountRequest;
function loadSignInAccount() {
  const owner=state.account?.id || state.user?.id;
  if (signInAccountRequest?.owner===owner && signInAccountRequest) return signInAccountRequest.promise;
  const request={owner};
  request.promise=api('auth/session').then(({account})=>{
    if (!account && signInAccountRequest===request) signInAccountRequest=undefined;
    return account;
  }).catch(error=>{
    if (signInAccountRequest===request) signInAccountRequest=undefined;
    throw error;
  });
  signInAccountRequest=request;
  return request.promise;
}

async function showAthleteSignIn(surface) {
  try {
    const account=await loadSignInAccount();
    if (surface.isConnected && account) {
      surface.innerHTML=signInMethods(account);
      return;
    }
  } catch {}
  finally { surface.removeAttribute('aria-busy'); }
  if (surface.isConnected) surface.querySelector('[role="status"]').textContent='Не удалось загрузить способы входа.';
}

const profileIcon=path=>`<svg width="23" height="23" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="${path}"/></svg>`;
const profileIcons={
  key:profileIcon('M15 7h.01M10.5 10a5.5 5.5 0 1 1 3.5 3.5L11 17H8v3H3v-4z'),
  heart:profileIcon('M20.5 5.7a5.4 5.4 0 0 0-7.7 0l-.8.9-.8-.9a5.45 5.45 0 1 0-7.7 7.7L12 21l8.5-7.6a5.4 5.4 0 0 0 0-7.7Z'),
  stats:profileIcon('M4 20v-7m8 7V4m8 16V9'),
  next:profileIcon('m9 6 6 6-6 6'),
  training:profileIcon('M3 9v6m4-9v12m10-12v12m4-9v6M1 12h2m4 0h10m4 0h2')
};

function preferenceKey(key){return 'tempo.'+key+'.'+state.user.id}
function preferredSport(){
  try{return localStorage.getItem(preferenceKey('sport'))||''}catch{return ''}
}
function favoriteCoaches(){
  try{
    const list=JSON.parse(localStorage.getItem(preferenceKey('coaches'))||'[]');
    return new Set(Array.isArray(list)?list:[]);
  }catch{return new Set()}
}
function favoriteButton(coach){
  if(state.user?.role!=='athlete'||coach.samplePhoto)return '';
  const saved=favoriteCoaches().has(coach.id);
  return `<button type="button" class="save-coach" data-save-coach="${esc(coach.id)}" aria-label="Избранное · ${esc(coach.name)}" aria-pressed="${saved}">${profileIcons.heart}</button>`;
}
function profileRow(href,icon,label,extra=''){
  return `<a class="profile-row" href="${href}">${icon}<span>${label}</span>${extra?`<small>${extra}</small>`:''}${profileIcons.next}</a>`;
}
function profileHead(title){
  return `<div class="profile-head"><a href="#profile" aria-label="Назад в профиль">${backIcon}</a><h1>${title}</h1></div>`;
}
function profileOverview(){
  const {user,ownCoach:coach}=state;
  const name=coach?.name||user.name||'Тренер';
  const now=Date.now(),bookings=state.bookings||[];
  const planned=bookings.filter(b=>!b.lesson?.finished&&b.status==='confirmed'&&Date.parse(b.time)>now).length;
  const done=bookings.filter(b=>b.lesson?.finished).length;
  const portrait=coach?.hasPhoto||user.hasCoachPhoto?`<img src="/photo/${encodeURIComponent(user.id)}" alt="">`:
    `<span class="member-initials">${esc(name.trim().split(/\s+/).slice(0,2).map(part=>part.charAt(0)).join(''))}</span>`;
  const identity=coachApp?`<div class="coach-portrait">${portrait}</div><div class="member-name"><span>${esc(coach?.sport||'Тренер')}</span><h2>${esc(name)}</h2></div>`:athleteAvatar(user.hasAthletePhoto);
  const stat=(href,count,icon,text)=>`<a href="${href}"><strong>${count}</strong>${icon}<span>${text}</span></a>`;
  return `<article class="tempo-profile athlete-profile-sheet">
    <h1 class="profile-title">Профиль</h1>
    <section class="profile-person">
      <div class="athlete-avatar-tools">${identity}</div>
      ${coachApp?reviewPanel():cameraDialog()}
      <a class="button primary profile-edit" href="${coachApp?'#edit-profile':'#profile/edit'}">${menuIcons.pencil}${coachApp?'Редактировать анкету':'Редактировать профиль'}</a>
      ${coachApp&&coach?profileRow('#profile/preview',workspaceIcons.profile,'Как видит спортсмен'):''}
    </section>
    <div class="profile-summary">
      ${stat('#cabinet/upcoming',planned,menuIcons['calendar-days'],'Впереди')}
      ${stat('#activity',done,profileIcons.stats,'Завершено')}
    </div>
    <section class="profile-group"><h2>${profileIcons.training}Мои тренировки</h2>
      ${profileRow('#cabinet/upcoming',menuIcons['calendar-days'],'Расписание')}
      ${profileRow('#cabinet/reply',menuIcons['clipboard-list'],'Заявки на тренировку')}
      ${coachApp?'':profileRow('#profile/favorites',profileIcons.heart,'Избранные тренеры')+
        profileRow('#requests',menuIcons.search,'Получить предложения тренеров')}
    </section>
    <section class="profile-group"><h2>Мои данные</h2>
      ${profileRow('#profile/personal',workspaceIcons.profile,'Личные данные')}
      ${coachApp?profileRow('#profile/reviews',profileIcons.heart,'Отзывы'):''}
      ${profileRow('#profile/account',profileIcons.key,'Вход и аккаунт')}
    </section>
  </article>`;
}
function profileDetails(){
  const person={...state.user,...state.ownCoach};
  const row=(title,value)=>value?`<div><dt>${title}</dt><dd>${esc(value)}</dd></div>`:'';
  const birthday=person.birthDate?.split('-').reverse().join('.');
  return `${profileHead('Личные данные')}
    <section class="profile-group"><dl class="personal-lines">
      <div data-account-date hidden><dt>Дата создания</dt><dd></dd></div><div data-member-email hidden><dt>Электронная почта</dt><dd><button type="button" data-copy-email title="Скопировать почту"></button><small role="status"></small></dd></div>
      ${row('Имя',person.firstName)}${row('Фамилия',person.lastName)}${row('Отчество',person.patronymic)}
      ${row(birthday?'Дата рождения':'Год рождения',birthday||person.birthYear)}
      ${coachApp?'':row('Цель тренировок',person.goal)+row('Уровень подготовки',person.preparation)+row('Удобное метро',metroText(person))}
    </dl><a class="button primary profile-edit" href="${coachApp?'#edit-profile':'#profile/edit'}">${menuIcons.pencil}Редактировать</a></section>
    ${coachApp?'':`<section class="profile-group"><h2>Мой спорт</h2>
      <p>${esc(preferredSport()||'Выберите вид спорта для быстрого поиска тренеров.')}</p>
      ${preferredSport()?`<a class="button primary" href="#search/sport/${encodeURIComponent(preferredSport())}">Найти тренера</a>`:''}
      ${profileRow('#profile/sport',profileIcons.training,preferredSport()?'Изменить спорт':'Выбрать спорт')}</section>`}`;
}
function renderProfile(section){
  if(!coachApp&&(section==='edit'||state.user.needsAthleteProfile)){
    view.innerHTML=athleteProfile();
    watchProfile();
    return;
  }
  let html;
  if(section==='personal'){
    html=profileDetails();
  }else if(section==='account'){
    html=profileHead('Аккаунт')+`<section class="account-methods profile-group" data-profile-sign-in aria-busy="true"><h2>Способы входа</h2><p role="status">Загружаем…</p></section>${profileActions()}`;
  }else if(section==='favorites'&&!coachApp){
    const saved=favoriteCoaches();
    html=profileHead('Избранные тренеры')+(state.coaches.filter(c=>saved.has(c.id)).map(c=>trainerCard(c,'favorites')).join('')||
      '<section class="profile-group"><h2>Здесь появятся ваши тренеры</h2><p>Нажмите на сердце в каталоге или в анкете тренера.</p><a class="button primary profile-edit" href="#catalog">Открыть каталог</a></section>');
  }else if(section==='sport'&&!coachApp){
    html=profileHead('Мой спорт')+`<section class="profile-group"><label>Вид спорта<select data-preferred-sport><option value="">Не выбран</option>${sportChoices().filter(s=>s!=='Другое').map(s=>`<option ${s===preferredSport()?'selected':''}>${esc(s)}</option>`).join('')}</select></label><p>Выбор сохранится в этом браузере.</p><button class="primary profile-edit" data-set-sport>Сохранить</button></section>`;
  }else if(coachApp&&section==='phone'){
    location.replace('#settings');
    return;
  }else if(coachApp&&section==='preview'&&state.ownCoach){
    html=profileHead('Публичная анкета')+trainerPage(state.user.id);
  }else if(coachApp&&section==='reviews'){
    html=profileHead('Отзывы')+'<section class="profile-group profile-feedback" role="status">Загружаем отзывы…</section>';
  }else{
    view.innerHTML=profileOverview();
    return;
  }
  view.innerHTML=`<article class="tempo-profile athlete-profile-sheet">${html}</article>`;
  const email=view.querySelector('[data-member-email]');
  if(email)loadSignInAccount().then(account=>{
    const address=account?.email||account?.emails?.[0];
    if(!email.isConnected)return;
    const created=view.querySelector('[data-account-date]');
    if(Number.isFinite(Date.parse(account?.createdAt))){
      created.hidden=false;
      created.querySelector('dd').textContent=new Date(account.createdAt).toLocaleDateString('ru-RU');
      created.parentElement.append(created);
    }
    if(!address)return;
    email.hidden=false;
    const button=email.querySelector('button');
    button.textContent=address;
    button.onclick=async()=>{
      try{await navigator.clipboard.writeText(address);email.querySelector('small').textContent='Скопировано'}
      catch{email.querySelector('small').textContent='Выделите адрес и скопируйте вручную'}
    };
  }).catch(()=>{});
  if(section==='account')void showAthleteSignIn(view.querySelector('[data-profile-sign-in]'));
  if(section==='reviews')void loadFeedback(view.querySelector('.profile-feedback'),state.user.id);
}
view.addEventListener('click',e=>{
  const favorite=e.target.closest('[data-save-coach]');
  const sport=e.target.closest('[data-set-sport]');
  if(!favorite&&!sport)return;
  try{
    if(sport){
      localStorage.setItem(preferenceKey('sport'),view.querySelector('[data-preferred-sport]').value);
      move('#profile/personal');
    }else{
      const saved=favoriteCoaches(),id=favorite.dataset.saveCoach;
      if(saved.has(id))saved.delete(id);else saved.add(id);
      localStorage.setItem(preferenceKey('coaches'),JSON.stringify([...saved]));
      favorite.setAttribute('aria-pressed',String(saved.has(id)));
      if(location.hash==='#profile/favorites')renderProfile('favorites');
      else if(document.getElementById('catalog-results')){
        updateCatalog();
        view.querySelector(`[data-save-coach="${CSS.escape(id)}"]`)?.focus({preventScroll:true});
      }
    }
  }catch{notice.textContent='Разрешите сохранение данных сайта в браузере.'}
});

const gamepadIcon=profileIcon('M8 6h8c3 0 4 3 5 7l1 5c0 3-3 3-5 1l-2-3H9l-2 3c-2 2-5 2-5-1l1-5c1-4 2-7 5-7Z M6 11h4m-2-2v4m7-3h.1m2 2h.1');
// Рико. Учебные экраны изолированы от форм, ссылок и событий настоящего кабинета.
const rikoProgress=new Map();
function rikoKey(){
  const user=state.user;
  if(!accountWorkspace || adminSite || !user?.id || user.needsAthleteProfile || user.needsCoachProfile ||
     user.role!==(coachApp?'coach':'athlete'))return '';
  return `svoy.riko.video.1.${user.role}.${user.id}`;
}
function rikoRead(key){
  try{return rikoProgress.get(key)??localStorage.getItem(key)}
  catch{return rikoProgress.get(key)}
}
function rikoSave(key,value){
  rikoProgress.set(key,value);
  try{localStorage.setItem(key,value)}catch{}
}
function rikoFox(pose){
  return `<i class="riko-fox" aria-hidden="true" style="--rx:${(pose-1)%4*100/3}%;--ry:${Math.floor((pose-1)/4)*100/3}%"></i>`;
}
function rikoInvite(){
  const key=rikoKey();
  if(!key)return '';
  const saved=rikoRead(key);
  if(['later','finished'].includes(saved))return '';
  const step=rikoStep(saved);
  return `<div class="riko-invite">
    <button type="button" data-riko-open>${rikoFox(1)}<span><strong>${step?'Продолжим урок?':'Урок с Рико'}</strong>
    <small>${coachApp?'Как принять запись':'Как записаться'}</small>
    <b>${step?'Продолжить · '+(step+1)+' из '+rikoLessons().length:'Смотреть · '+rikoLessons().length+' видео'} ${profileIcons.next}</b></span></button>
    <button type="button" data-riko-hide aria-label="Скрыть приглашение">${menuIcons.x}</button></div>`;
}
function rikoLauncher(){
  return rikoKey()?`<button type="button" data-riko-open>${rikoFox(2)}<span>Обучение с Рико</span>${profileIcons.next}</button>`:'';
}
function rikoLessons(){
  return coachApp?[
    'На главной нажмите «Ответить спортсменам» в блоке новых записей.',
    'В разделе «Ждут ответа» найдите Михаила. Сверьте время, место и цену.',
    'Если условия подходят, нажмите «Подтвердить условия».',
    'Откройте «Предстоящие». Здесь появится подтверждённое занятие.'
  ]:[
    'На главной нажмите на поиск и введите «Бокс».',
    'Нажмите «Посмотреть тренеров», чтобы увидеть все варианты.',
    'У Анны занятия у метро «Динамо». Откройте её анкету.',
    'Проверьте стоимость и нажмите «Записаться».',
    'Выберите день и нажмите «Выбрать время».',
    'Укажите время начала занятия. В примере это 09:00.',
    'Нажмите «Проверить заявку» и сверьте время и цену.',
    'Отправьте заявку. В «Тренировках» можно проверить её статус.'
  ];
}
function rikoStep(saved){
  const n=Number(saved);
  return Number.isInteger(n)&&n>0&&n<rikoLessons().length?n:0;
}
function openRiko(origin){
  const key=rikoKey();
  if(!key || document.getElementById('riko-tour'))return;
  const steps=rikoLessons(),dialog=document.createElement('dialog');
  let step=rikoStep(rikoRead(key)),dispose=()=>{};
  dialog.id='riko-tour';
  dialog.setAttribute('aria-label','Видеоурок с Рико');
  dialog.dataset.owner=key;
  dialog.dataset.route=location.hash;
  document.body.append(dialog);
  function paint(){
    dispose();
    const last=step===steps.length-1;
    const count='Видео '+(step+1)+' из '+steps.length;
    rikoSave(key,String(step));
    dialog.innerHTML=`
      <div class="rk-layout">
        <div class="rk-bar">
          <button type="button" data-back aria-label="Назад"><svg viewBox="0 0 24 24" aria-hidden="true"><path d="M15 5l-7 7 7 7"/></svg></button>
          <div class="rk-dots" aria-hidden="true">${steps.map((_,i)=>`<i class="${i<step?'done':i===step?'current':''}"></i>`).join('')}</div>
          <button type="button" data-close aria-label="Закрыть урок">${menuIcons.x}</button>
        </div>
        <div class="rk-note" tabindex="-1">
          ${rikoFox(last?16:[1,5,7,11,3,4,8][step])}
          <div><strong>Рико · ${count}</strong><h2>${steps[step]}</h2></div>
        </div>
        <div class="rk-frame">
          <video muted playsinline preload="auto" disablepictureinpicture aria-label="${steps[step]}"></video>
          <span role="status">Загрузка видео…</span>
        </div>
        <div class="rk-panel">
          <div class="rk-time" aria-hidden="true"><i></i></div>
          <div class="rk-row">
            <button type="button" data-play disabled>Пауза</button>
            <span class="rk-clock" aria-hidden="true"></span>
            <button type="button" data-next disabled>${last?'Завершить':'Далее'}<svg aria-hidden="true" viewBox="0 0 24 24"><path d="${last?'M4 12l5 5L20 6':'M4 12h16m-7-7 7 7-7 7'}"/></svg></button>
          </div>
          <small>Учебное видео. Данные не отправляются.</small>
        </div>
      </div>`;
    const find=s=>dialog.querySelector(s);
    const video=find('video'),play=find('[data-play]'),next=find('[data-next]'),status=find('[role=status]'),time=find('.rk-time i');
    const clock=find('.rk-clock');
    let disposed=false,failed=false,watchdog,frame,shown=-1;
    function unlock(){
      clock.hidden=true;
      next.disabled=false;
    }
    function fail(){
      if(disposed||failed)return;
      failed=true;
      video.pause();
      clearTimeout(watchdog);
      status.textContent='Видео не загрузилось. Прочитайте подсказку Рико или повторите загрузку.';
      status.hidden=false;
      play.disabled=false;
      play.textContent='Повторить';
      unlock();
    }
    function wait(){
      clearTimeout(watchdog);
      watchdog=setTimeout(fail,15000);
    }
    function run(){
      if(failed){paint();return}
      if(video.ended)video.currentTime=0;
      wait();
      video.play().catch(()=>{
        if(disposed||failed)return;
        if(video.error)return fail();
        clearTimeout(watchdog);
        play.disabled=false;
        play.textContent='Смотреть';
        status.hidden=true;
      });
    }
    function toggle(){
      if(video.paused||failed)run();
      else video.pause();
    }
    function draw(){
      if(disposed||failed)return;
      if(video.duration){
        time.style.transform='scaleX('+video.currentTime/video.duration+')';
        if(!clock.hidden&&shown!==Math.floor(video.currentTime)){
          shown=Math.floor(video.currentTime);
          const stamp=n=>Math.floor(n/60)+':'+String(n%60).padStart(2,'0');
          clock.textContent=stamp(shown)+'  /  '+stamp(Math.ceil(video.duration));
        }
      }
      if(!video.paused)frame=requestAnimationFrame(draw);
    }
    video.onwaiting=wait;
    video.onerror=fail;
    video.onplaying=()=>{
      if(failed||disposed){video.pause();return}
      clearTimeout(watchdog);
      play.disabled=false;
      play.textContent='Пауза';
      status.hidden=true;
      cancelAnimationFrame(frame);
      draw();
    };
    video.onpause=()=>{
      clearTimeout(watchdog);
      if(!failed&&!disposed)play.textContent=video.ended?'Повторить':'Смотреть';
    };
    video.onended=()=>{
      play.textContent='Повторить';
      time.style.transform='scaleX(1)';
      unlock();
    };
    const background=()=>{if(document.hidden)video.pause()};
    document.addEventListener('visibilitychange',background);
    dispose=()=>{
      disposed=true;
      clearTimeout(watchdog);
      cancelAnimationFrame(frame);
      document.removeEventListener('visibilitychange',background);
      video.onwaiting=video.onerror=video.onended=video.onpause=video.onplaying=null;
      video.pause();
      video.removeAttribute('src');
      video.load();
    };
    find('[data-back]').onclick=()=>{if(step===0)dialog.close();else{step--;paint()}};
    find('[data-close]').onclick=()=>dialog.close();
    play.onclick=video.onclick=toggle;
    next.onclick=()=>{
      if(next.disabled||disposed)return;
      next.disabled=true;
      if(last){rikoSave(key,'finished');dialog.close()}
      else{step++;paint()}
    };
    if(!dialog.open)dialog.showModal();
    dialog.scrollTop=0;
    find('.rk-note').focus({preventScroll:true});
    video.muted=true;
    video.src='/map/winter/tutorial-222-slots/'+(coachApp?'coach':'athlete')+'-'+(step+1)+'.mp4?v=223';
    run();
  }
  dialog.addEventListener('close',()=>{
    dispose();
    dialog.remove();
    if(key!==rikoKey())return;
    const invite=view.querySelector('.riko-invite');
    if(invite)invite.outerHTML=rikoInvite();
    const fallback=view.querySelector('.riko-invite [data-riko-open]')||nav.querySelector('[data-open-menu]');
    (origin.isConnected && !origin.closest('dialog:not([open])')?origin:fallback)?.focus({preventScroll:true});
  },{once:true});
  paint();
}
document.addEventListener('click',event=>{
  const button=event.target.closest('[data-riko-open],[data-riko-hide]');
  if(!button || !rikoKey())return;
  if(button.hasAttribute('data-riko-hide')){
    rikoSave(rikoKey(),'later');
    button.closest('.riko-invite').remove();
    return;
  }
  button.closest('dialog')?.close();
  openRiko(button);
});

function quickDrawer(route,id) {
  const training=coachApp?[
    ['cabinet','Мои тренировки',menuIcons['calendar-days']],
    ['requests','Заявки спортсменов',menuIcons['clipboard-list']],
    ['edit-profile','Изменить анкету',menuIcons.pencil],
    ['statistics','Статистика',menuIcons.users]
  ]:[
    ['catalog','Все тренеры',menuIcons.users],
    ['search','Подбор по району',menuIcons.search],
    ['requests','Мои заявки',menuIcons['clipboard-list']],
    ['cabinet','Мои тренировки',menuIcons['calendar-days']]
  ];
  const current=route==='chat'&&id==='support'?'chat/support':['request','new-request'].includes(route)?'requests':route;
  const section=(label,items)=>`<section class="drawer-group" aria-label="${label}"><h2>${label}</h2>
    ${items.map(([key,title,icon])=>`<a href="${accountHref(key)}" ${key==='search'?'data-start-search':''} ${current===key?'aria-current="page"':''}>
      <i aria-hidden="true">${icon}</i><span>${title}</span>${key==='chat/support'?'<span data-menu-unread="support" hidden></span>':''}${profileIcons.next}</a>`).join('')}</section>`;
  return `<button type="button" data-open-menu aria-controls="athlete-menu" aria-haspopup="dialog" aria-expanded="false">${menuIcons.menu} Меню <span data-unread-badge hidden></span></button>
    <dialog id="athlete-menu" class="athlete-drawer" aria-label="Меню">
      <div class="drawer-header"><strong>Меню</strong><button type="button" data-close-menu autofocus aria-label="Закрыть меню">${menuIcons.x}</button></div>
      <div class="drawer-links">
        <a class="drawer-person" href="${accountHref('profile')}"><i aria-hidden="true"></i><span><strong>${esc(state.user.name||'Мой профиль')}</strong><small>${coachApp?'Тренер':'Спортсмен'} · Открыть профиль</small></span>${profileIcons.next}</a>
        ${section('Тренировки',training)}
        ${coachApp?'':section('Активность',[
          ['trail','Путь недели',profileIcon('M4 20 9 5l4 9 3-6 5 12H4Z M7 12l2 2 2-2')],
          ['games','Игры и испытания',gamepadIcon]
        ])}
        ${section('Сервис',[['chat/support','Поддержка',menuIcons['life-buoy']],['settings','Настройки',workspaceIcons.settings]])}
        ${rikoLauncher()}
        <a class="switch-role" href="${coachApp?'https://svtp.duckdns.org/account':'https://coach.svtp.duckdns.org/account'}">${profileIcon('M4 8h16l-4-4M20 16H4l4 4')}<span>${coachApp?'К спортсменам':'К тренерам'}</span></a>
      </div>
    </dialog>`;
}
async function showTrainerMap(){
  const el=view.querySelector('#home-map');
  if(!el)return;
  const groups=new Map();
  for(const coach of directory()){
    const p=coach.trainingPoint||coach.point;
    if(!Array.isArray(p)||p.length!==2||!p.every(Number.isFinite)||Math.abs(p[0])>85||Math.abs(p[1])>180)continue;
    const key=p.join(',');
    if(!groups.has(key))groups.set(key,{point:[p[1],p[0]],people:[]});
    groups.get(key).people.push(coach);
  }
  const status=el.nextElementSibling;
  const choices=status.nextElementSibling;
  function show(people){
    choices.innerHTML=people.map(c=>`<a href="#trainer/${encodeURIComponent(c.id)}/map"><span><strong>${esc(c.name)}</strong><small>${esc(c.sport)} · ${esc(metroText(c))} · ${money(c.price)}${c.samplePhoto?' · Демо':''}</small></span>→</a>`).join('');
    status.hidden=true;
    choices.querySelector('a')?.focus({preventScroll:true});
  }
  const fallback=()=>{el.hidden=true;el.parentElement.querySelector('[data-map-reset]').hidden=true;show([...groups.values()].flatMap(g=>g.people));status.hidden=false;status.textContent='Карта недоступна. Выберите тренера из списка.';};
  let map;
  try{
    await loadSearchLibrary();
    if(!el.isConnected)return;
    map=TempoMap.create({container:el,center:[37.6176,55.7558],zoom:10},fallback);
    const bounds=new maplibregl.LngLatBounds();
    for(const {point,people} of groups.values()){
      bounds.extend(point);
      const pin=document.createElement('button');
      pin.type='button';
      pin.className='trainer-pin';
      pin.setAttribute('aria-label',people.map(c=>c.name).join(', '));
      const first=people[0];
      const initials=first.name.trim().split(/\s+/).slice(0,2).map(s=>s[0]).join('');
      pin.textContent=initials;
      if(first.samplePhoto)pin.classList.add('winter-pin');
      if(first.hasPhoto||first.samplePhoto){
        const photo=new Image();
        photo.alt='';
        photo.onload=()=>pin.replaceChildren(photo);
        photo.src=first.samplePhoto||'/photo/'+encodeURIComponent(first.id);
      }
      if(people.length>1)pin.dataset.count=people.length;
      pin.onclick=()=>show(people);
      new maplibregl.Marker({element:pin,anchor:'bottom'}).setLngLat(point).addTo(map);
    }
    const fit=()=>groups.size?map.fitBounds(bounds,{padding:62,maxZoom:13,duration:0}):map.jumpTo({center:[37.6176,55.7558],zoom:10});
    fit();
    el.parentElement.querySelector('[data-map-reset]').onclick=fit;
    const observer=new MutationObserver(()=>{
      if(!el.isConnected){observer.disconnect();map.remove();}

    });
    observer.observe(view,{childList:true});
    observer.observe(document.documentElement,{attributes:true,attributeFilter:['data-landing-theme']});
    map.once('load',()=>{if(!el.hidden&&!choices.childElementCount)status.textContent=groups.size?(examples().length?'Нажмите на фото. В шапках — демо-тренеры.':'Нажмите на метку, чтобы выбрать тренера.'):'Пока нет тренеров с отмеченным местом занятий.';});
    map.on('error',()=>{if(!map.getStyle()?.layers?.length && el.isConnected)fallback();});
  }catch{map?.remove();fallback();}
}

function phoneAppNotice(){
  return `<article class="app-phone-notice"><div class="app-section-icon">${workspaceIcons.profile}</div><div><h2>Подтверждение телефона</h2><p>Привяжите или измените номер в приложении «Тренерская».</p><a class="button primary" href="/app-updates/coach-174.apk" data-release="coach" download>Скачать приложение</a></div></article>`;
}
function homeLink(icon,title,subtitle,href){
  return `<a class="app-home-link" href="${href}" ${href==='#search'?'data-start-search':''}><span class="app-section-icon">${icon}</span><span><strong>${title}</strong><small>${subtitle}</small></span><i aria-hidden="true">›</i></a>`;
}
function seasonCard(tone,pose,label,title,action,href){
  return `<a class="season-card ${tone}" href="${href}">
    <span><small>${esc(label)}</small><strong>${esc(title)}</strong>
    <b>${esc(action)}<i aria-hidden="true">›</i></b></span>${rikoFox(pose)}
  </a>`;
}
function workspaceHome() {
  const today=new Date().toLocaleDateString('ru-RU',{day:'numeric',month:'long',timeZone:'Europe/Moscow'});
  const future=(state.bookings||[]).filter(b=>['pending','confirmed'].includes(b.status)&&Date.parse(b.time)>Date.now())
    .sort((a,b)=>Date.parse(a.time)-Date.parse(b.time));
  const next=future.filter(b=>b.status==='confirmed');
  const pending=future.filter(b=>b.status==='pending'&&!b.agreed?.includes(state.user?.id));
  const first=next[0];
  const weekday=new Date().toLocaleDateString('ru-RU',{weekday:'long',timeZone:'Europe/Moscow'});
  const banner=seasonCard('ice',11,'Сегодня · '+weekday,today,'Расписание','#cabinet');
  const mapLink=homeLink(profileIcon('M20 10c0 5-8 12-8 12S4 15 4 10a8 8 0 1 1 16 0M15 10a3 3 0 1 1-6 0 3 3 0 0 1 6 0'),'Тренеры на карте','Открыть 2ГИС','#home/map');
  if(page()[1]==='map')return `<section class="app-home"><a href="${state.user?'#home':'#catalog'}">‹ ${state.user?'На главную':'К тренерам'}</a><article class="home-directory"><div class="map-title"><h2>Тренеры на карте 2ГИС</h2><button type="button" data-map-reset>Показать всех</button></div><div id="home-map" aria-label="Места занятий тренеров"></div><p role="status">Загружаем карту…</p><div class="pin-list" aria-live="polite"></div></article></section>`;
  if(!coachApp){
    const info=first&&trainingInformation(first);
    const training=`<article class="app-home-card grouped-home-links">
      <h2>Мои тренировки</h2>
      ${homeLink(menuIcons['calendar-days'],'Расписание','Ближайшие занятия и история','#cabinet')}
      ${homeLink(menuIcons['clipboard-list'],'Мои заявки','Отклики тренеров','#requests')}
    </article>`;
    return `<section class="app-home athlete-home">
      ${finder()}
      ${pending.length?`<a class="button primary" href="#cabinet/reply">Предложения ждут ответа · ${pending.length}</a>`:''}
      ${banner}
      ${first?`<article class="app-home-card next-session"><h2>Ближайшая тренировка</h2><strong class="app-time">${esc(date(first.time))} МСК</strong>
        <h3>${esc(info.coach?.name||'Тренер')}</h3><p>${esc([info.coach?.sport,info.place].filter(Boolean).join(' · '))}</p>
        <a class="button primary" href="#training/${encodeURIComponent(first.id)}">Детали тренировки</a></article>`:''}
      ${rikoInvite()}
      <article class="app-home-card grouped-home-links">
        ${homeLink(menuIcons.search,'Подбор по району','Выберите метро и расстояние','#search')}
        ${mapLink}
      </article>
      ${training}</section>`;
  }
  if(!state.ownCoach)return `<section class="app-home coach-dashboard">${banner}
      ${seasonCard('cool',7,'Первый шаг','Анкета тренера','Создать анкету','#edit-profile')}
      ${rikoInvite()}
      <article class="app-home-card grouped-home-links"><h2>Работа с учениками</h2>
      ${homeLink(menuIcons['calendar-days'],'Расписание','Ближайшие занятия и история','#cabinet')}
      ${mapLink}</article>${phoneAppNotice()}</section>`;
  const clock=new Intl.DateTimeFormat('ru-RU',{hour:'2-digit',minute:'2-digit',timeZone:'Europe/Moscow'});
  const time=first?date(first.time)+' — '+clock.format(new Date(Date.parse(first.time)+(first.durationMinutes||60)*60000))+' МСК':'Нет подтверждённых занятий';
  return `<section class="app-home coach-dashboard">${banner}
    ${pending.length?seasonCard('warm',2,'Ждут ответа · '+pending.length,'Новые записи','Ответить спортсменам','#cabinet/reply'):seasonCard('cool',7,'Работа с учениками','Заявки спортсменов','Посмотреть','#requests')}
    ${rikoInvite()}
    <article class="app-home-card"><h2>Ближайшая тренировка</h2><strong class="app-time">${esc(time)}</strong><p>${esc(first?.athleteName||'')}</p><a class="button primary" href="${first?'#training/'+encodeURIComponent(first.id):'#cabinet'}">${first?'Детали тренировки':'Открыть расписание'}</a></article>
    <article class="app-home-card grouped-home-links">
      ${pending.length?'':homeLink(menuIcons['calendar-days'],'Новые записи','Нет заявок без ответа','#cabinet/reply')}
      ${pending.length?homeLink(menuIcons.search,'Заявки спортсменов','Цели и бюджет на занятия','#requests'):''}
      ${homeLink(menuIcons['clipboard-list'],'Статистика','Занятия и просмотры','#statistics')}
      ${mapLink}
      <details class="home-more"><summary>Анкета тренера</summary>
        <a href="#profile">Посмотреть анкету</a><a href="#edit-profile">Изменить анкету</a>
      </details>
    </article>
  </section>`;
}
function coachActivityPage(){
  const {viewers=0,past=0,upcoming=0,days=[]}=state.coachStats||{};
  const peak=Math.max(1,...days.flatMap(day=>[day.views,day.trainings]));
  return `<a href="#activity">‹ Активность</a>
    <section aria-labelledby="coach-stats-title"><h2 id="coach-stats-title">Статистика</h2>${pulseCard(state.coachStats||{})}
    <details open class="coach-report"><summary>Календарь занятий и просмотры</summary>${activityChart()}
    <div class="coach-stat-cards"><article><strong>${viewers}</strong>Посетители анкеты за 7 дней</article><article><strong>${past}</strong>Прошедшие тренировки</article><article><strong>${upcoming}</strong>Предстоящие тренировки</article></div>
    <article class="coach-chart"><h3>Последние 7 дней</h3>
    ${!days.some(day=>day.views||day.trainings)?'<p class="muted">За последние 7 дней просмотров и тренировок пока нет.</p>':`
      <div class="coach-chart-key"><span>Просмотры анкеты</span><span>Тренировки</span></div>
      <ul>${days.map(({day,views,trainings})=>`<li aria-label="${day.slice(8)}.${day.slice(5,7)}: просмотры ${views}, тренировки ${trainings}">
        <div class="coach-chart-bars" aria-hidden="true"><div><small>${views}</small><i style="--height:${views/peak*100}%"></i></div><div><small>${trainings}</small><i style="--height:${trainings/peak*100}%"></i></div></div>
        <span aria-hidden="true">${day.slice(8)}.${day.slice(5,7)}</span></li>`).join('')}</ul>`}
    </article></details></section>`;
}

async function refreshNotifications() {
  if (!state?.user || document.hidden) return;
  const owner=state.user.id;
  const request=++notificationRequest;
  try {
    const {messages,unreadChats}=await api('notifications');
    if (request!==notificationRequest || state.user?.id!==owner) return;
    if (accountWorkspace && !adminSite && unreadSnapshot?.owner===owner && unreadChats>unreadSnapshot.count) {
      void playMessageSound();
      if (!view.querySelector('.chat-panel[data-chat-peer]')) {
        let alert=document.querySelector('.chat-live-alert');
        if (!alert) {
          alert=document.createElement('a');
          alert.className='chat-live-alert button';
          alert.href='#chats';
          alert.setAttribute('role','status');
          document.body.append(alert);
        }
        alert.textContent='Новое сообщение · Открыть чаты';
        clearTimeout(chatAlertTimer);
        chatAlertTimer=setTimeout(()=>alert.remove(),6000);
      }
    }
    unreadSnapshot={owner,count:unreadChats};
    const unreadSupport=messages.filter(item=>!item.read).length;
    const count=unreadSupport+unreadChats;
    for (const badge of document.querySelectorAll('[data-unread-badge]')) {
      badge.textContent=String(count);
      badge.hidden=!count;
    }
    for (const badge of document.querySelectorAll('[data-menu-unread]')) {
      const unread=badge.dataset.menuUnread==='chats'?unreadChats:unreadSupport;
      badge.textContent=String(unread);
      badge.hidden=!unread;
      badge.setAttribute('aria-label',`Непрочитанных: ${unread}`);
    }
    const supportBadge=document.querySelector('[data-support-unread]');
    if (supportBadge) {
      supportBadge.textContent=String(unreadSupport);
      supportBadge.hidden=!unreadSupport;
    }
  } catch {}
}
function documentReviewCheck(profile) {
  return profile?.hasCertificate
    ? '<label class="admin-document-check"><input type="checkbox" name="documentsChecked"> Документы просмотрены и читаемы</label>'
    : '';
}
const adminProfilePage=document.body.hasAttribute('data-admin-profile');
// A removed or unreadable image must not leave a broken placeholder in the admin UI.
document.addEventListener('error',event=>{
  const img=event.target;
  if (!(img instanceof HTMLImageElement) || !img.hasAttribute('data-admin-photo')) return;
  if (img.dataset.adminPhoto==='container') img.parentElement?.remove();
  else img.remove();
},true);
function adminProfileHref(id,from='users') {
  return '/admin-profile.html?'+new URLSearchParams({id,from});
}
function adminProfileBack() {
  const from = new URLSearchParams(location.search).get('from');
  return '/account#'+(['overview','reviews'].includes(from)?from:'users');
}
function adminReviewQueue(queue,from) {
  return `<div class="admin-review-list">${queue.map(({profile})=>`
    <a class="admin-review-row" href="${esc(adminProfileHref(profile.id,from))}">
      <span class="admin-review-avatar" aria-hidden="true">${menuIcons.users}${profile.hasPhoto?`<img alt="" data-admin-photo src="/photo/${encodeURIComponent(profile.id)}">`:''}</span>
      <span class="admin-row-name"><strong>${esc(profile.name)}</strong><small>${esc([profile.sport,profile.place].filter(Boolean).join(' · '))}</small></span>
      <span class="admin-review-chip">${profile.certificatePhotoCount || (profile.hasCertificate?1:0)} док.</span>
      <span class="admin-review-action">Открыть анкету <span aria-hidden="true">→</span></span>
    </a>`).join('') || '<p class="admin-queue-empty">Анкет на проверке пока нет.</p>'}</div>`;
}
let adminReviewPage=1;
async function showModeration(surface, tab) {
  if (tab==='users') return showAdminUsers(surface);
  const overview=tab==='overview';
  const [data, users]=await Promise.all([
    api(overview?'moderation?queueLimit=5':'moderation?'+new URLSearchParams({view:'reviews',page:adminReviewPage})),
    overview?api('moderation?view=users'):Promise.resolve(null)
  ]);
  if (!surface.isConnected) return;
  const {queue=[],tickets=[],dialogs=[],queueTotal,total,page,pages}=data;
  if (!overview) adminReviewPage=page;
  const count=overview?(queueTotal??queue.length):(total??queue.length);
  const stats=[
    ['На проверке',count,'reviews',menuIcons['clipboard-list']],
    ['Профили',users?.total,'users',menuIcons.users],
    ['Открытые обращения',tickets.length,'support',menuIcons['life-buoy']],
    ['Диалоги',dialogs.length,'chats',workspaceIcons.chats]
  ];
  surface.innerHTML=`<div class="admin-page-heading"><div><h1>${overview?'Обзор':'Модерация анкет'}</h1>
    <p>${overview?'Анкеты тренеров, пользователи и поддержка.':'Откройте анкету и проверьте документы. После одобрения тренер появится в каталоге и на карте.'}</p></div>
    ${overview?'<a class="button admin-shortcut" href="#users">Управление пользователями →</a>':''}</div>
    ${overview?`<div class="admin-metrics">${stats.map(([label,count,route,icon])=>`
      <a class="admin-metric" href="#${route}"><span class="admin-metric-icon">${icon}</span><strong>${count ?? '—'}</strong>
      <span>${label}</span></a>`).join('')}</div>`:''}
    <section class="admin-queue"><div class="admin-queue-heading"><h2>Очередь на проверку <span>${count}</span></h2>
      ${overview?'<a href="#reviews">Вся очередь →</a>':''}</div>
      ${adminReviewQueue(queue,tab)}
      ${!overview && pages>1?`<nav class="row admin-pagination" aria-label="Страницы очереди"><button type="button" data-review-page="${page-1}" ${page===1?'disabled':''}>Назад</button><span>Страница ${page} из ${pages}</span><button type="button" data-review-page="${page+1}" ${page===pages?'disabled':''}>Далее</button></nav>`:''}</section>`;
  surface.querySelectorAll('[data-review-page]').forEach(button=>button.addEventListener('click',()=>{
    adminReviewPage=Number(button.dataset.reviewPage);
    void run(()=>showModeration(surface,'reviews'));
  }));
}
const adminUsersFilters={q:'',page:1,order:'asc',status:'',role:''};
let adminUserListView='profiles';
const adminAccountsFilters={q:'',page:1};
async function showAdminUsers(surface) {
  surface.innerHTML=`<div class="admin-page-heading"><div><h1>Пользователи</h1><p>Анкеты спортсменов и тренеров, их данные и записи.</p></div></div>
  <section class="admin-create-banner" aria-labelledby="admin-create-title">
    <div><span class="admin-create-eyebrow">НОВАЯ АНКЕТА</span><h2 id="admin-create-title">Добавить тренера или спортсмена</h2>
      <p>Для нового пользователя начните регистрацию. Если аккаунт уже есть, найдите его и создайте анкету.</p></div>
    <div class="admin-create-banner-actions"><button type="button" class="primary" data-open-admin-registration>Начать регистрацию <span aria-hidden="true">→</span></button>
      <button type="button" data-find-admin-account>Найти существующий аккаунт</button></div>
  </section>
  <div class="location-tools admin-user-list-tabs" aria-label="Тип списка"><button type="button" data-list-view="profiles" aria-pressed="${adminUserListView==='profiles'}" class="${adminUserListView==='profiles'?'primary':''}">С анкетой</button><button type="button" data-list-view="accounts" aria-pressed="${adminUserListView==='accounts'}" class="${adminUserListView==='accounts'?'primary':''}">Без анкеты</button></div>
  <article class="admin-user-search">
    <label>Имя или ID пользователя<input type="search" maxlength="100" placeholder="Например, 12 или Иванов" value="${esc(adminUserListView==='accounts'?adminAccountsFilters.q:adminUsersFilters.q)}"></label>
    <label ${adminUserListView==='accounts'?'hidden':''}>Порядок по ID<select name="order">
      <option value="asc" ${adminUsersFilters.order==='asc'?'selected':''}>Сначала меньшие ID</option>
      <option value="desc" ${adminUsersFilters.order==='desc'?'selected':''}>Сначала большие ID</option>
    </select></label>
  </article><details class="admin-profile-section admin-registration" id="admin-registration">
    <summary>Регистрация нового пользователя</summary>
    <div class="admin-registration-inner">
      <p class="admin-registration-intro">Заполните данные. Код придёт пользователю на почту, а ссылку для завершения регистрации нужно будет ему передать.</p>
      <ol class="admin-registration-steps"><li>Введите данные</li><li>Отправьте код и ссылку</li><li>Добавьте анкету</li></ol>
      <form class="admin-profile-edit" data-form="admin-registration">
        <label>Фамилия<input name="lastName" autocomplete="family-name" required maxlength="50"></label>
        <label>Имя<input name="firstName" autocomplete="given-name" required maxlength="50"></label>
        <label>Имя пользователя<input name="username" autocomplete="off" required pattern="[A-Za-z][A-Za-z0-9_]{2,31}" aria-describedby="admin-username-hint"><small id="admin-username-hint">Латинские буквы, цифры и подчёркивание; от 3 до 32 символов.</small></label>
        <label>Почта пользователя<input type="email" name="email" autocomplete="email" required maxlength="254"></label>
        <button class="primary" type="submit">Отправить код на почту</button>
        <div class="admin-registration-result" data-registration-result role="status" aria-live="polite"></div>
      </form>
    </div>
  </details><div class="location-tools admin-user-filters" aria-label="Тип профиля" ${adminUserListView==='accounts'?'hidden':''}>
    <button type="button" data-users-role="">Все</button>
    <button type="button" data-users-role="coach">Тренеры</button>
    <button type="button" data-users-role="athlete">Спортсмены</button>
  </div><div class="location-tools admin-user-filters" aria-label="Статус профиля" ${adminUserListView==='accounts'?'hidden':''}>
    <button type="button" data-users-status="">Все статусы</button>
    <button type="button" data-users-status="pending">На проверке <span data-pending-count></span></button>
  </div><div data-user-results></div>
`;
  const results=surface.querySelector('[data-user-results]');
  const registration=surface.querySelector('#admin-registration');
  surface.querySelector('[data-open-admin-registration]').addEventListener('click',()=>{
    registration.open=true;
    registration.scrollIntoView({behavior:matchMedia('(prefers-reduced-motion: reduce)').matches?'auto':'smooth',block:'start'});
    registration.querySelector('input')?.focus({preventScroll:true});
  });
  surface.querySelector('[data-find-admin-account]').addEventListener('click',()=>{
    if(adminUserListView==='accounts') {
      const search=surface.querySelector('input[type=search]');
      search.scrollIntoView({behavior:matchMedia('(prefers-reduced-motion: reduce)').matches?'auto':'smooth',block:'center'});
      search.focus({preventScroll:true});
    } else {
      adminUserListView='accounts';
      void run(async()=>{
        await showAdminUsers(surface);
        if (!surface.isConnected) return;
        const search=surface.querySelector('input[type=search]');
        search?.focus({preventScroll:true});
      });
    }
  });
  let version=0,timer;
  surface.querySelectorAll('[data-list-view]').forEach(button=>button.addEventListener('click',()=>{
    adminUserListView=button.dataset.listView;
    void run(()=>showAdminUsers(surface));
  }));
  if (adminUserListView==='accounts') {
    const loadAccounts=async()=>{
    const request=++version;
    results.innerHTML='<p class="muted" role="status">Загружаем аккаунты…</p>';
    let accounts,page,pages,total;
    try { ({accounts=[],page,pages,total}=await api('moderation?'+new URLSearchParams({view:'accounts',...adminAccountsFilters}))); }
    catch (error) {
      if (surface.isConnected && adminUserListView==='accounts' && request===version) results.innerHTML='<p role="alert">Не удалось загрузить аккаунты без анкет. Проверьте подключение и попробуйте снова.</p><button type="button" data-retry-accounts>Повторить</button>';
      results.querySelector('[data-retry-accounts]')?.addEventListener('click',()=>void loadAccounts());
      return;
    }
    if (!surface.isConnected || adminUserListView!=='accounts' || request!==version) return;
    adminAccountsFilters.page=page;
    results.innerHTML=`<div class="admin-results-heading"><strong>Аккаунты без анкет</strong><span role="status">Найдено: ${total}</span></div>
      <p class="muted">Пользователь ещё не создал анкету спортсмена или тренера.</p><div class="admin-user-grid">${accounts.map(account=>`
      <article class="admin-account-only"><strong>${esc([account.lastName,account.firstName].filter(Boolean).join(' ')||account.username||'Пользователь')}</strong>
        <span>${esc([account.username,account.email].filter(Boolean).join(' · '))}</span><small>ID аккаунта: ${esc(account.id)}</small><span class="admin-user-status">${account.protected?'Администратор · профиль не создан':'Профиль не создан'}</span>
        ${account.protected?'':`<div class="admin-create-profile"><strong>Создать анкету</strong><p>Новая анкета будет черновиком. Для публикации тренера её нужно заполнить и одобрить.</p>
          <div class="admin-create-profile-actions"><button type="button" class="primary" data-account-profile="coach" data-account-id="${esc(account.id)}">Добавить тренера</button><button type="button" data-account-profile="athlete" data-account-id="${esc(account.id)}">Добавить спортсмена</button></div><p data-create-profile-result role="status"></p></div>
        <details class="admin-account-only-actions"><summary>Управление аккаунтом</summary>
          <form data-account-only-email="${esc(account.id)}"><label>Новая основная почта<input type="email" name="email" maxlength="254" required></label>
          <small>Пользователь должен сначала добавить и подтвердить эту почту.</small><button type="submit">Сменить почту</button><p role="status"></p></form>
          <button type="button" class="admin-delete-button" data-account-only-delete="${esc(account.id)}">Удалить аккаунт</button>
          <p data-account-only-result role="status"></p></details>`}</article>`).join('')||'<p>Аккаунты не найдены.</p>'}</div>
      ${pages>1?`<nav class="row admin-pagination" aria-label="Страницы аккаунтов"><button type="button" data-account-page="${page-1}" ${page===1?'disabled':''}>Назад</button><span>Страница ${page} из ${pages}</span><button type="button" data-account-page="${page+1}" ${page===pages?'disabled':''}>Далее</button></nav>`:''}`;
    results.querySelectorAll('[data-account-page]').forEach(button=>button.addEventListener('click',()=>{adminAccountsFilters.page=Number(button.dataset.accountPage);void loadAccounts();}));
    results.querySelectorAll('[data-account-profile]').forEach(button=>button.addEventListener('click',async()=>{
      const card=button.closest('.admin-create-profile');
      const status=card.querySelector('[data-create-profile-result]');
      const buttons=card.querySelectorAll('button');
      status.textContent='Создаём анкету…';buttons.forEach(item=>item.disabled=true);
      try {
        const created=await api('moderation/profile',{accountOnly:true,id:button.dataset.accountId,action:'add',role:button.dataset.accountProfile});
        if (!created?.id) throw new Error('Анкета создана, но её не удалось открыть. Обновите список пользователей.');
        location.assign(adminProfileHref(created.id));
      } catch (error) { status.textContent=error.message||'Не удалось создать анкету.';buttons.forEach(item=>item.disabled=false); }
    }));
    results.querySelectorAll('[data-account-only-email]').forEach(form=>form.addEventListener('submit',async event=>{
      event.preventDefault();event.stopPropagation();
      const button=form.querySelector('button'), status=form.querySelector('[role=status]');
      status.textContent='';button.disabled=true;
      try {
        await api('moderation/manage-account',{accountOnly:true, id:form.dataset.accountOnlyEmail, action:'email', email:form.elements.email.value.trim()});
        status.textContent='Основная почта обновлена.';
      } catch(error) { status.textContent=error.message; }
      finally { button.disabled=false; }
    }));
    results.querySelectorAll('[data-account-only-delete]').forEach(button=>button.addEventListener('click',async()=>{
      if(window.prompt('Аккаунт будет удалён. Для подтверждения введите УДАЛИТЬ')!=='УДАЛИТЬ') return;
      const status=button.parentElement.querySelector('[data-account-only-result]');
      status.textContent='';button.disabled=true;
      try {
        await api('moderation/manage-account',{accountOnly:true, id:button.dataset.accountOnlyDelete, action:'delete', confirm:'УДАЛИТЬ'});
        await loadAccounts();
      } catch(error) { status.textContent=error.message; button.disabled=false; }
    }));
    };
    surface.querySelector('input[type=search]').addEventListener('input',event=>{
      adminAccountsFilters.q=event.target.value.trim();adminAccountsFilters.page=1;version++;
      clearTimeout(timer);timer=setTimeout(()=>{if(surface.isConnected && adminUserListView==='accounts') void loadAccounts();},220);
    });
    await loadAccounts();
    return;
  }
  const load=async()=>{
    const request=++version;
    const query=new URLSearchParams({view:'users',...adminUsersFilters});
    const {users,page,pages,total,pendingCount,start}=await api('moderation?'+query);
    if (!surface.isConnected || request!==version) return;
    adminUsersFilters.page=page;
    surface.querySelector('[data-pending-count]').textContent=pendingCount ? `(${pendingCount})` : '';
    for (const filter of surface.querySelectorAll('[data-users-status]')) {
      const selected=filter.dataset.usersStatus===adminUsersFilters.status;
      filter.classList.toggle('primary',selected);
      filter.setAttribute('aria-pressed',String(selected));
    }
    for (const filter of surface.querySelectorAll('[data-users-role]')) {
      const selected=filter.dataset.usersRole===adminUsersFilters.role;
      filter.classList.toggle('primary',selected);
      filter.setAttribute('aria-pressed',String(selected));
    }
    results.innerHTML=`<div class="admin-results-heading"><strong>Список пользователей</strong><span role="status">Найдено: ${total}</span></div><div class="admin-user-grid">${users.map((user,index)=>`
      <a class="admin-user-row" href="${esc(adminProfileHref(user.id))}">
        <span class="admin-list-avatar" aria-hidden="true">${esc((user.name||'').trim().split(/\s+/).filter(Boolean).slice(0,2).map(word=>Array.from(word)[0]).join('').toLocaleUpperCase('ru')||'—')}${user.hasPhoto?`<img src="/photo/${encodeURIComponent(user.id)}" alt="" data-admin-photo loading="lazy" decoding="async">`:''}</span>
        <span class="admin-user-copy"><strong>${esc(user.name||'Пользователь')}</strong><small>${user.role==='coach'?'Тренер':'Спортсмен'} · ID ${esc(user.profileNumber??'—')}${user.profile?.sport?' · '+esc(user.profile.sport):''}</small>
          <span class="admin-user-status" data-banned="${!!user.banned}">${user.banned?'Заблокирован':({pending:'На проверке',approved:'Опубликован',changes:'На доработке',rejected:'Отклонена',archived:'В архиве',draft:'Черновик'}[user.review?.status]||'Активен')}</span></span>
        <span class="admin-open-profile">Открыть <span aria-hidden="true">→</span></span>
      </a>`).join('')||'<p>Пользователи не найдены.</p>'}</div>
      ${pages>1?`<nav class="row admin-pagination" aria-label="Страницы пользователей">
        <button type="button" data-user-page="${page-1}" ${page===1?'disabled':''}>Назад</button>
        <span>Страница ${page} из ${pages}</span>
        <button type="button" data-user-page="${page+1}" ${page===pages?'disabled':''}>Далее</button>
      </nav>`:''}`;
    // Old or unavailable photos should leave readable initials instead of a broken image.
    for (const img of results.querySelectorAll('.admin-list-avatar img')) {
      const fallback=()=>img.remove();
      img.addEventListener('error',fallback,{once:true});
      if (img.complete && !img.naturalWidth) fallback();
    }
    results.onclick=event=>{
      const button=event.target.closest('button');
      if (!button) return;
      if (button.dataset.userPage!==undefined) {
        adminUsersFilters.page=Number(button.dataset.userPage);
        void run(load);
      }
    };
  };
  surface.querySelector('input').addEventListener('input',event=>{
    adminUsersFilters.q=event.target.value.trim();
    adminUsersFilters.page=1;
    version++;
    clearTimeout(timer);
    timer=setTimeout(()=>{if(surface.isConnected) void run(load);},220);
  });
  surface.querySelector('select').addEventListener('change',event=>{
    clearTimeout(timer);
    adminUsersFilters.order=event.target.value;
    adminUsersFilters.page=1;
    void run(load);
  });
  for (const filter of surface.querySelectorAll('[data-users-status]')) {
    filter.addEventListener('click',()=>{
      clearTimeout(timer);
      adminUsersFilters.status=filter.dataset.usersStatus;
      adminUsersFilters.page=1;
      void run(load);
    });
  }
  for (const filter of surface.querySelectorAll('[data-users-role]')) {
    filter.addEventListener('click',()=>{
      clearTimeout(timer);
      adminUsersFilters.role=filter.dataset.usersRole;
      adminUsersFilters.page=1;
      void run(load);
    });
  }
  await load();
}
function adminDisplayDate(value) {
  return value && Number.isFinite(new Date(value).getTime()) ? date(value) : '';
}
function adminAccountOverview({user,profiles=[],bookings=[],historyTotal=0,viewers7d,canAdd,addRole}) {
  const fullName=[user.lastName,user.firstName,user.patronymic].filter(Boolean).join(' ');
  const born=user.birthDate ? user.birthDate.split('-').reverse().join('.') : user.birthYear;
  const facts=[['ФИО',fullName],['Дата рождения или год',born],['Регистрация',adminDisplayDate(user.createdAt)],
    ['Последняя активность',adminDisplayDate(user.lastSeen)]].filter(([,value])=>value);
  return `<section class="admin-profile-section admin-account-overview"><h2>Сведения об аккаунте</h2>
    <div class="admin-profile-stats">
      <div><strong>${bookings.length}</strong><span>Предстоящие тренировки</span></div>
      <div><strong>${historyTotal}</strong><span>Записи в истории</span></div>
      ${Number.isInteger(viewers7d)?`<div><strong>${viewers7d}</strong><span>Посетители анкеты за 7 дней</span></div>`:''}
    </div>
    ${facts.length?`<dl>${facts.map(([label,value])=>`<div><dt>${esc(label)}</dt><dd>${esc(value)}</dd></div>`).join('')}</dl>`:''}
    ${profiles.length?`<div class="admin-linked-profiles"><strong>Профили аккаунта</strong>
    ${profiles.map(profile=>profile.id===user.id
      ? `<span>${profile.role==='coach'?'Тренер':'Спортсмен'} · текущий</span>`
      : `<a href="${esc(adminProfileHref(profile.id))}">${profile.role==='coach'?'Тренер':'Спортсмен'}${profile.profileNumber!=null?' #'+esc(profile.profileNumber):''} →</a>`).join('')}</div>`:''}
    ${canAdd?`<div class="admin-add-linked"><p>Можно добавить второй тип анкеты к этому аккаунту.</p><form data-form="admin-profile" data-id="${esc(user.id)}" data-role="${addRole}">
      <button type="submit" value="add">Добавить анкету ${addRole==='coach'?'тренера':'спортсмена'}</button></form></div>`:''}
  </section>`;
}
function renderAdminUserActions(page,{bookings,history=[],historyTotal=0,addRole,canAdd,user}) {
  const actions=page.querySelector('[data-admin-user-actions]');
  actions.innerHTML=`<section class="admin-profile-section admin-user-bookings"><h3>Предстоящие тренировки</h3>
    ${bookings.map(booking=>`<details class="admin-training-item">
      <summary><span class="admin-training-copy"><strong>${esc(booking.partnerName||'Участник')}</strong>
        <small>${esc(date(booking.time))} МСК</small></span>
        <span class="admin-training-status" data-confirmed="${booking.status==='confirmed'}">${booking.status==='confirmed'?'Подтверждена':'Ожидает согласования'}</span>
        <span class="admin-training-chevron" aria-hidden="true">${backIcon}</span></summary>
      <form data-form="admin-booking" data-id="${esc(booking.id)}" data-version="${esc(booking.version)}">
        <label>Причина изменения<input name="reason" maxlength="300" required></label>
        ${timeInput(booking.time)}
        <div class="location-tools"><button type="submit" value="move">Перенести тренировку</button>
        <button type="submit" value="cancel">Отменить тренировку</button></div>
      </form></details>`).join('')||'<p class="muted">Тренировок пока нет.</p>'}</section>
    <details class="admin-profile-section admin-booking-history"><summary>История тренировок <span>${historyTotal}</span></summary>
      ${history.length?`<ul>${history.map(booking=>`<li><span><strong>${esc(booking.partnerName||'Участник')}</strong><small>${esc(adminDisplayDate(booking.time)||'Дата не указана')}</small></span><span class="admin-training-status">${esc(({confirmed:'Была подтверждена',cancelled:'Отменена',declined:'Отклонена',expired:'Истекла',completed:'Завершена',pending:'На согласовании'})[booking.status]||'Другая запись')}</span></li>`).join('')}</ul>
        ${historyTotal>history.length?`<p class="muted">Последние ${history.length} из ${historyTotal}</p>`:''}`:'<p class="muted">Записей пока нет.</p>'}
    </details>`;
}
function devicePanel({privacy,user}){
  if(!privacy?.version)return '<p class="muted">Устройство пока не привязано.</p>';
  const when=ms=>esc(new Date(ms).toLocaleString('ru-RU'));
  const {devices,addresses,places}=privacy;
  return `<details class="admin-profile-section"><summary>Устройства и входы · ${devices.length}</summary>
    <p>Согласие · ${esc(privacy.version)} · ${when(privacy.acceptedAt)}</p>
    ${devices.map(device=>`<details><summary>Android · ${esc(device.id.slice(0,8))} · ${device.blocked?'Заблокирован':'Активен'}</summary>
      <p>Последний вход · ${when(device.at)} · ${device.role==='coach'?'Тренер':'Спортсмен'}</p>
      ${device.blocked?`<p>Причина · ${esc(device.reason)}</p>`:''}
      <form data-device-action="${esc(device.id)}" data-ban="${!device.blocked}">
        <label>Причина решения<input name="reason" minlength="4" maxlength="240" required></label>
        <p>Ограничение действует на все аккаунты с этим кодом Android. Устройство может быть общим.</p>
        <button type="submit">${device.blocked?'Снять ограничение':'Заблокировать устройство'}</button>
        <p role="status"></p>
      </form></details>`).join('')}
    <h3>Последние IP-адреса</h3>
    ${addresses.map(a=>`<p>${esc(a.ip)} · ${when(a.at)} · ${esc(a.device.slice(0,8))}</p>`).join('')||'Записей нет'}
    <h3>Места поиска, сохранённые пользователем</h3>
    ${places.map(p=>`<p>${esc(p.lat)}, ${esc(p.lon)} · ${when(p.at)}</p>`).join('')||'Записей нет'}
  </details>`;
}

async function showAdminProfile(surface) {
  const id=new URLSearchParams(location.search).get('id');
  if (!id) { surface.textContent='Укажите анкету пользователя.'; return; }
  let details;
  try {
    details=await api('moderation?view=user&id='+encodeURIComponent(id));
  } catch (error) {
    surface.textContent=error.message;
    return;
  }
  if (!surface.isConnected) return;
  const {user}=details;
  const {profile,review}=user;
  surface.dataset.userId=user.id;
  const name=profile?.name||user.name||'Пользователь';
  const initials=name.trim().split(/\s+/).slice(0,2).map(word=>Array.from(word)[0]).join('').toLocaleUpperCase('ru');
  const facts=(profile?[
    ['Вид спорта',profile.sport],['Метро',profile.place],['Специализация',profile.specialty],['Навыки',profile.skills],
    ['Опыт',profile.experience],['Стаж',profile.years],['Обучение и работа',profile.workHistory],['Сертификаты',profile.certificates],['Стоимость',Number.isFinite(profile.price)?money(profile.price):'']
  ]:[['Цель тренировок',user.goal],['Удобное метро',user.metro]]).filter(([,value])=>value!==undefined && value!==null && value!=='');
  document.title=name+' · Свой темп';
  surface.innerHTML=`<div class="admin-profile-header">
    <div class="admin-profile-avatar" aria-hidden="true">${esc(initials||'—')}${(profile?.hasPhoto||user.hasPhoto)?
      `<img src="/photo/${encodeURIComponent(user.id)}" alt="" data-admin-photo>`:''}</div>
    <div class="admin-profile-identity">
      <h1 id="admin-profile-title">${esc(name)}</h1>
      <p>${user.profileNumber!=null?`<span>ID #${esc(user.profileNumber)}</span>`:""}<span>${user.role==='coach'?'Тренер':'Спортсмен'}</span>
        <span class="admin-user-status" data-banned="${!!user.banned}">${user.banned?'Заблокирован':({pending:'На проверке',approved:'Опубликована',changes:'На доработке',archived:'В архиве',rejected:'Отклонена',draft:'Черновик'}[review?.status]||'Активен')}</span></p>
    </div>
  </div><div class="admin-profile-body">
    <div class="admin-profile-main">
    ${facts.length||(profile?.hasPhoto||user.hasPhoto)?`<section class="admin-profile-section admin-profile-overview"><h2>Данные анкеты</h2>
      <div class="admin-profile-overview-grid ${(profile?.hasPhoto||user.hasPhoto)?'has-portrait':''}">
        ${(profile?.hasPhoto||user.hasPhoto)?`<a class="admin-portrait-link" href="/photo/${encodeURIComponent(user.id)}" target="_blank" rel="noopener" aria-label="Открыть фото в полном размере"><img class="admin-profile-photo" src="/photo/${encodeURIComponent(user.id)}" alt="Фото пользователя" data-admin-photo="container"></a>`:''}
        ${facts.length?`<dl>${facts.map(([label,value])=>`<div><dt>${esc(label)}</dt><dd>${esc(value)}</dd></div>`).join('')}</dl>`:''}
      </div></section>`:''}
    ${profile&&review?`<section id="admin-profile-media" class="admin-profile-section admin-media-section"><h2>Фото и документы</h2>
      <p class="muted">JPG, PNG или WebP до 10 МБ. Изображения обрабатываются перед сохранением.</p>
      ${review.status==='approved'?'<p class="admin-media-notice">После изменения фото или документов анкета вернётся на проверку.</p>':''}
      ${profile.hasCertificate?`<div class="trainer-certificates">${coachCertificateLinks(profile,20)}</div>`:''}
      <div class="admin-media-forms">
        <form data-admin-media="photo"><label>Фото тренера<input name="file" type="file" accept="image/jpeg,image/png,image/webp" required></label><button type="submit">${profile.hasPhoto?'Заменить фото':'Добавить фото'}</button><p role="status"></p></form>
        <form data-admin-media="certificate"><label>Грамота или сертификат<input name="file" type="file" accept="image/jpeg,image/png,image/webp" required></label><button type="submit">Добавить документ</button><p role="status"></p></form>
      </div><small class="muted">Можно загрузить до 20 документов по одному. Текст на фото документа должен быть читаемым.</small>
    </section>`:''}
    ${adminAccountOverview(details)}
    <details id="admin-account-controls" class="admin-profile-section admin-profile-controls" open><summary>Управление аккаунтом ${backIcon}</summary>
      <p class="muted">Основные данные профиля и действия с аккаунтом.</p>
      <form class="admin-profile-edit" data-form="admin-profile-details" data-id="${esc(user.id)}">
        <label>Фамилия<input name="lastName" value="${esc(user.lastName||'')}" required maxlength="60"></label>
        <label>Имя<input name="firstName" value="${esc(user.firstName||'')}" required maxlength="60"></label>
        <label>Отчество<input name="patronymic" value="${esc(user.patronymic||'')}" maxlength="60"></label>
        ${user.role==='athlete'?`<label>Дата рождения<input type="date" name="birthDate" value="${esc(user.birthDate||'')}" ${user.birthDate?'required':''}></label>`:''}
        ${!user.birthDate?`<label>Год рождения<input type="number" name="birthYear" inputmode="numeric" min="1900" max="${new Date().getFullYear()}" value="${esc(user.birthYear||'')}"></label>`:''}
        ${user.role==='athlete'?`
        <label>Цель тренировок<textarea name="goal" maxlength="240">${esc(user.goal||'')}</textarea></label>
        <label>Уровень подготовки<textarea name="preparation" maxlength="400">${esc(user.preparation||'')}</textarea></label>`:''}
        ${profile?`
        <label>Вид спорта<input name="sport" maxlength="40" value="${esc(profile.sport||'')}"></label>
        ${metroField(profile,'place','Станция метро')}
        <label>Радиус выезда, км<input type="number" name="travel" min="0" max="25" step="1" value="${esc(profile.travel??'')}"></label>
        <label>Специализация<input name="specialty" maxlength="80" value="${esc(profile.specialty||'')}"></label>
        <label>Навыки<textarea name="skills" maxlength="600">${esc(profile.skills||'')}</textarea></label>
        <label>Обучение и работа<textarea name="workHistory" maxlength="600">${esc(profile.workHistory||'')}</textarea></label>
        <label>Опыт, лет<input type="number" name="years" min="0" max="80" value="${esc(profile.years??'')}"></label>
        <label>Стоимость, ₽<input type="number" name="price" min="0" max="100000" step="1" value="${esc(profile.price??'')}"></label>
        <label>Сертификаты<textarea name="certificates" maxlength="400">${esc(profile.certificates||'')}</textarea></label>
        <p class="admin-form-hint">Фото и документы можно добавить выше. Для отправки на проверку нужен подтверждённый телефон тренера.</p>`:''}
        <button class="primary">Сохранить данные профиля</button>
        <p data-profile-save-status role="status" aria-live="polite"></p>
      </form>
      <details class="admin-account-sensitive"><summary>Почта, блокировка и удаление</summary>
      <p class="muted">Действия влияют на доступ пользователя к аккаунту.</p>
      <form data-form="admin-manage-account" data-action="email" data-id="${esc(user.id)}">
        <label>Новая основная почта<input type="email" name="email" required maxlength="254"></label>
        <p class="muted">Пользователь сначала добавляет и подтверждает этот адрес в своём аккаунте.</p>
        <button>Сменить основную почту</button>
        <p data-account-result role="status"></p>
      </form>
      <form data-form="admin-account-ban" data-id="${esc(user.id)}" data-banned="${!user.banned}">
        <button>${user.banned?'Разблокировать':'Заблокировать аккаунт'}</button>
      </form>
      <form class="admin-danger" data-form="admin-manage-account" data-action="delete" data-id="${esc(user.id)}">
        <button class="admin-delete-button">Удалить аккаунт</button>
        <p data-account-result role="status"></p>
      </form>
      </details>
    </details>
    <div data-admin-user-actions><p class="muted">Загружаем тренировки…</p></div>
    ${devicePanel(details)}</div>
    ${profile&&review?`<aside class="admin-profile-section admin-profile-moderation" aria-label="Модерация анкеты">
      <h2>Модерация</h2>
    <p class="admin-publication-hint">${user.banned?'Аккаунт заблокирован и не показывается в каталоге.':review?.status==='approved'?'Анкета одобрена и доступна в каталоге сайта и приложения.':review?.status==='pending'?'Анкета на проверке. После одобрения она появится в каталоге сайта и приложения.':review?.status==='archived'?'Анкета в архиве и не показывается в каталоге.':'Анкета пока не показывается в каталоге. Заполните обязательные данные и отправьте на проверку.'}</p>
    ${['draft','changes','rejected'].includes(review?.status)?`<div class="admin-publication-steps"><strong>Что нужно для проверки</strong><ol><li><button type="button" data-admin-scroll="admin-account-controls">Заполните и сохраните данные анкеты</button>: ФИО, год рождения, спорт, опыт, метро и квалификацию.</li><li><button type="button" data-admin-scroll="admin-profile-media">Добавьте фото и сертификат</button>.</li><li>Убедитесь, что тренер подтвердил телефон, затем отправьте анкету на проверку.</li></ol><small>Сервер проверит заполнение при отправке.</small></div><form data-form="admin-profile" data-id="${esc(user.id)}" data-version="${review.version}"><button class="primary" type="submit" value="submit">Отправить на проверку</button><p data-profile-result role="status" aria-live="polite"></p></form>`:''}
    ${review?.time || review?.text?`<div class="admin-review-note">${review.time?`<small>Последнее решение · ${esc(adminDisplayDate(review.time))}</small>`:""}${review.text?`<p>${esc(review.text)}</p>`:""}</div>`:''}
    ${['pending','approved'].includes(review?.status)?`
      <form data-form="moderation-review" data-id="${esc(user.id)}" data-version="${review.version}">
        ${review.status==='pending'?documentReviewCheck(profile):''}
        <label>Причина решения<textarea name="text" maxlength="1500" placeholder="Что тренеру нужно исправить"></textarea></label>
        <div class="location-tools">${review.status==='pending'?'<button class="primary" value="approved">Одобрить и опубликовать</button>':''}
        <button value="changes">Вернуть на доработку</button>
        </div><p data-review-result role="status"></p>
      </form>`:''}
    ${profile&&review?.status!=='archived'?`<form data-form="admin-profile" data-id="${esc(user.id)}" data-version="${review.version}">
      <button type="submit" value="archive">Убрать анкету в архив</button></form>`:''}
    </aside>`:''}</div>`;
  surface.querySelectorAll('form[data-admin-media]').forEach(form=>{
    form.onsubmit=async event=>{
      event.preventDefault();event.stopPropagation();
      const status=form.querySelector('[role=status]');
      const file=form.elements.file.files?.[0];
      if(!file) { status.textContent='Выберите изображение.'; return; }
      const buttons=surface.querySelectorAll('form[data-admin-media] button');
      buttons.forEach(button=>button.disabled=true);
      status.textContent='Обрабатываем и сохраняем изображение…';
      try {
        const kind=form.dataset.adminMedia;
        const data=await encodePhoto(file,kind==='certificate');
        await api('moderation/profile-media',{id:user.id,version:review.version,kind,data});
        await showAdminProfile(surface);
      } catch(error) {
        status.textContent=error.message||'Не удалось сохранить изображение.';
        buttons.forEach(button=>button.disabled=false);
      }
    };
  });
  surface.querySelectorAll('[data-admin-scroll]').forEach(button=>button.addEventListener('click',()=>{
    const section=surface.querySelector('#'+button.dataset.adminScroll);
    if(!section)return;
    if(section.tagName==='DETAILS')section.open=true;
    section.scrollIntoView({behavior:matchMedia('(prefers-reduced-motion: reduce)').matches?'auto':'smooth',block:'start'});
    section.querySelector('input,textarea,button')?.focus({preventScroll:true});
  }));
  surface.querySelectorAll('form[data-device-action]').forEach(form=>{
    form.onsubmit=async e=>{
      e.preventDefault();e.stopPropagation();
      const ban=form.dataset.ban==='true';
      if(!confirm(ban?'Ограничить вход с этого устройства для всех аккаунтов?':'Снять блокировку устройства?'))return;
      const button=form.querySelector('button');
      button.disabled=true;
      try{
        await api('moderation/device',{id:form.dataset.deviceAction,userId:user.id,reason:form.elements.reason.value,ban});
        await showAdminProfile(surface);
      }catch(error){form.querySelector('[role=status]').textContent=error.message;button.disabled=false;}
    };
  });
  renderAdminUserActions(surface,details);
}
function adminParticipantAvatar(id,hasPhoto) {
  return id&&hasPhoto?`<span class="chat-avatar admin-participant-avatar"><img src="/photo/${encodeURIComponent(id)}" alt="" data-admin-photo="container" loading="lazy"></span>`:'';
}
async function showAdminChats(surface) {
  const {dialogs=[]}=await api('moderation?queueLimit=0');
  if (!surface.isConnected) return;
  surface.innerHTML=`<h1>Чаты пользователей</h1><div class="chat-list">${dialogs.map(dialog=>{
    const sender=dialog.lastSender===dialog.coachId?dialog.coachName:
      dialog.lastSender===dialog.athleteId?dialog.athleteName:dialog.lastSender==='admin'?'Поддержка':'';
    return `<a class="chat-preview admin-chat-preview" href="#chat/${encodeURIComponent(dialog.coachId)}/${encodeURIComponent(dialog.athleteId)}">
      <span class="admin-participant-avatars">${adminParticipantAvatar(dialog.athleteId,dialog.athleteHasPhoto)}${adminParticipantAvatar(dialog.coachId,dialog.coachHasPhoto)}</span>
      <span class="chat-preview-copy"><strong>${esc(dialog.athleteName)} ↔ ${esc(dialog.coachName)}</strong><small>${sender?`<b>${esc(sender)}:</b> `:''}${esc(dialog.last||'')}</small></span>
      <span class="chat-preview-meta">${dialog.time?chatPreviewDay.format(dialog.time):''}</span>
    </a>`;
  }).join('')||'<p class="muted">Диалогов пока нет.</p>'}</div>`;
}
function adminSupportReadKey(userId) {
  const admin=state.account?.id||state.user?.id;
  return admin?`svoy-admin-support-read:${admin}:${userId}`:'';
}
function adminSupportUnread(item) {
  const key=adminSupportReadKey(item.userId);
  let seen=0;
  try { seen=Number(key && localStorage.getItem(key))||0; } catch {}
  return (item.pendingTimes||[]).filter(time=>Number(time)>seen).length;
}
function markAdminSupportRead(userId,messages) {
  if (document.hidden) return;
  const key=adminSupportReadKey(userId);
  if (!key) return;
  const last=messages.reduce((time,message)=>message.sender===userId?Math.max(time,Number(message.time)||0):time,0);
  try {
    if (last>Number(localStorage.getItem(key))) localStorage.setItem(key,String(last));
  } catch {}
}
async function showAdminSupport(surface) {
  const {threads,reports}=await api('moderation?view=support');
  if (!surface.isConnected) return;
  const preview=(item,report=false)=>{
    const unread=report?0:adminSupportUnread(item);
    return `<a class="chat-preview admin-chat-preview" href="#support/${encodeURIComponent(item.userId)}${report?'/'+encodeURIComponent(item.id):''}">
      <span class="admin-participant-avatars">${adminParticipantAvatar(item.userId,item.hasPhoto)}</span>
      <span class="chat-preview-copy"><strong>${esc(item.name||'Пользователь')}</strong><small>${esc(item.text||'')}</small></span>
      <span class="chat-preview-meta">${item.time?chatPreviewDay.format(item.time):''}
        ${unread?`<span class="chat-unread" aria-label="Непрочитанных сообщений: ${unread}">${unread}</span>`:''}</span>
    </a>`;
  };
  const html=`<h1>Обращения</h1>
    ${reports.length?`<h2>Жалобы</h2><div class="chat-list">${reports.map(item=>preview(item,true)).join('')}</div>`:''}
    <h2>Диалоги с поддержкой</h2><div class="chat-list">${threads.map(item=>preview(item)).join('')||'<p class="chat-empty">Обращений пока нет.</p>'}</div>`;
  if (surface.dataset.content!==html) {
    surface.innerHTML=html;
    surface.dataset.content=html;
  }
}

const adminChatBookings=new WeakMap();
function openAdminBookingEditor(panel) {
  const dialog=panel.querySelector('[data-admin-booking-editor]');
  const content=dialog.querySelector('[data-booking-editor-content]');
  const {bookings,athleteName,peer}=adminChatBookings.get(panel)||{bookings:[]};
  content.innerHTML=bookings.map(booking=>`<details class="admin-chat-booking">
    <summary><strong>${esc(date(booking.time))}</strong> <small>${booking.status==='confirmed'?'Подтверждена':'На согласовании'}</small></summary>
    <form data-form="admin-booking" data-id="${esc(booking.id)}" data-version="${esc(booking.version)}">
      ${timeInput(booking.time)}
      <label>Дополнительные детали<textarea name="details" rows="3" maxlength="600" placeholder="Место встречи, ориентир или что взять с собой">${esc(booking.details||'')}</textarea></label>
      <label>По чьей просьбе<select name="requestedBy">
        <option value="">Не указано</option>
        <option value="athlete">Спортсмен · ${esc(athleteName||'')}</option>
        <option value="coach">Тренер · ${esc(peer?.name||'')}</option>
      </select></label>
      <label>Причина изменения<input name="reason" maxlength="300" required></label>
      <div class="admin-booking-buttons">
        <button type="submit" class="primary" value="edit">Сохранить изменения</button>
        <button type="submit" value="cancel">Отменить тренировку</button>
      </div>
      <p role="status" data-booking-result></p>
    </form></details>`).join('')||'<p class="muted">Предстоящих тренировок нет.</p>';
  if (bookings.length===1) content.querySelector('details').open=true;
  if (!dialog.open) dialog.showModal();
}
function openAdminChat(coach,athlete,supportUser='',report='') {
  setWorkspaceDockVisible(false);
  view.innerHTML=`<section class="chat-panel admin-chat-panel" data-chat-peer="${esc(coach)}" data-admin-athlete="${esc(athlete)}" data-admin-support="${esc(supportUser)}" data-report-id="${esc(report)}">
    <header class="chat-header"><a class="button chat-back" href="${supportUser?'#support':'#chats'}" aria-label="${supportUser?'К обращениям':'К списку чатов'}">${backIcon}</a>
      <div class="chat-peer-heading"><span class="chat-peer-copy"><strong data-admin-chat-title>Диалог</strong></span></div>
      ${supportUser?'':'<button type="button" class="admin-chat-training-button" data-open-admin-bookings disabled>Тренировки</button>'}
    </header>
    ${report?`<div class="admin-support-report" hidden><strong data-report-title></strong>
      <button type="button" data-view-evidence>Переписка по жалобе</button>
      <dialog class="chat-contact-dialog"><form method="dialog"><button aria-label="Закрыть переписку">Закрыть</button></form><div data-evidence></div></dialog>
    </div>`:''}
    <div class="chat-messages" data-chat-messages role="log" aria-label="Сообщения" tabindex="0"><p class="chat-empty">Загружаем переписку…</p></div>
    <p data-chat-status role="status"></p>
    <form class="chat-compose" data-form="admin-chat-send" hidden>
      <textarea name="text" aria-label="Сообщение" placeholder="${supportUser?'Ответ поддержки…':'Сообщение от администратора…'}" rows="1" maxlength="1500" required></textarea>
      <button type="submit" class="primary" aria-label="${report?'Ответить и закрыть жалобу':'Отправить сообщение'}">↑ <span class="chat-send-label">${report?'Ответить и закрыть':'Отправить'}</span></button>
    </form>
    ${supportUser?'':`<dialog class="chat-contact-dialog admin-booking-editor" data-admin-booking-editor aria-labelledby="admin-booking-editor-title">
      <form method="dialog" class="admin-booking-editor-head"><h2 id="admin-booking-editor-title">Тренировки в этом чате</h2><button aria-label="Закрыть">×</button></form>
      <div data-booking-editor-content></div>
    </dialog>`}</section>`;
  const panel=view.firstElementChild;
  const form=panel.querySelector('.chat-compose');
  panel.querySelector('[data-open-admin-bookings]')?.addEventListener('click',()=>openAdminBookingEditor(panel));
  form.elements.text.addEventListener('keydown',event=>{
    if(!enterToSend || event.key!=='Enter'||event.shiftKey||event.isComposing||event.repeat) return;
    event.preventDefault();
    if(!form.querySelector('button').disabled) form.requestSubmit();
  });
  panel.querySelector('[data-view-evidence]')?.addEventListener('click',async()=>{
    const dialog=panel.querySelector('dialog');
    const content=dialog.querySelector('[data-evidence]');
    content.textContent='Загружаем переписку…';
    dialog.showModal();
    try {
      const result=await api('moderation/conversation?ticket='+encodeURIComponent(report));
      content.innerHTML=adminChatMessages(result.messages,()=>false);
    } catch (error) {
      content.textContent=error.message;
    }
  });
  void run(()=>loadAdminChat(panel));
  chatTimer=window.setInterval(()=>{if(panel.isConnected && !document.hidden) void loadAdminChat(panel).catch(()=>{});},10000);
}
async function loadAdminChat(panel) {
  const history=panel.querySelector('[data-chat-messages]');
  const supportUser=panel.dataset.adminSupport;
  const reportId=panel.dataset.reportId;
  const query=new URLSearchParams(supportUser?
    {supportUser,report:reportId}:{peer:panel.dataset.chatPeer,athlete:panel.dataset.adminAthlete});
  const request=Number(panel.dataset.request||0)+1;
  panel.dataset.request=String(request);
  const data=await api('moderation/conversation?'+query);
  if (!panel.isConnected || Number(panel.dataset.request)!==request) return;
  const {messages,peer,athleteName,canReply,report}=data;
  if (!supportUser) {
    adminChatBookings.set(panel,{bookings:data.bookings||[],athleteName,peer});
    panel.querySelector('[data-open-admin-bookings]').disabled=false;
  }
  panel.querySelector('[data-admin-chat-title]').textContent=supportUser?(data.name||'Пользователь'):athleteName+' ↔ '+peer.name;
  panel.querySelector('.chat-compose').hidden=supportUser?Boolean(reportId&&(!report||report.closed)):!canReply;
  const reportBar=panel.querySelector('.admin-support-report');
  if (reportBar && report) {
    reportBar.hidden=false;
    reportBar.querySelector('[data-report-title]').textContent='Жалоба'+(report.subjectNumber?` на профиль #${report.subjectNumber}`:'')+(report.closed?' · закрыта':'');
    reportBar.querySelector('button').hidden=Boolean(report.closed||!report.peerId);
  }
  const visits=(data.trainingVisits||[]).map(visit=>`<section class="visit-card admin-training-qr">
    <strong>${esc(visit.coachName)}</strong><time datetime="${esc(visit.time)}">${esc(date(visit.time))} МСК</time>
    ${visit.qr?`<details><summary>Показать QR-код тренировки</summary><img loading="lazy" src="data:image/png;base64,${esc(visit.qr)}" alt="QR-код тренировки"></details>`:
      visit.qrPending?'<small>QR-код появится за 5 минут до начала тренировки.</small>':visit.checked?'<small>QR-код отсканирован</small>':'<small>QR-код сейчас недоступен.</small>'}
    </section>`).join('');
  const html=adminChatMessages(messages,message=>supportUser?message.sender==='support':message.admin||message.sender===peer.id)+visits;
  if (history.dataset.content!==html) {
    const nearBottom=!history.dataset.content||history.scrollHeight-history.scrollTop-history.clientHeight<60;
    history.innerHTML=html;
    history.dataset.content=html;
    if (nearBottom) history.scrollTop=history.scrollHeight;
  }
  if (supportUser && history.scrollHeight-history.scrollTop-history.clientHeight<60) {
    markAdminSupportRead(supportUser,messages);
  }
}
function adminChatMessages(messages,isOwn) {
  let previousDay='';
  return messages.map(message=>{
    const day=message.time?chatThreadDay.format(message.time):'';
    const separator=day && day!==previousDay?`<div class="chat-day"><span>${day}</span></div>`:'';
    previousDay=day;
    const right=isOwn(message)?' own':'';
    return `${separator}<div class="chat-line${right}">${adminParticipantAvatar(message.sender,message.hasPhoto)}<div class="chat-message${right}">${message.name?`<strong>${esc(message.name)}</strong>`: ''}
      <p>${esc(message.text)}</p>${message.time?`<small class="chat-message-meta">${chatPreviewTime.format(message.time)}</small>`:''}</div></div>`;
  }).join('')||'<p class="chat-empty">Сообщений пока нет.</p>';
}
function render() {
  document.querySelector('#station-sheet')?.close();
  const guide=document.getElementById('riko-tour');
  if(guide && (guide.dataset.owner!==rikoKey() || guide.dataset.route!==location.hash))guide.close();
  stopPulse?.();
  if(!adminSite)queueMicrotask(updateDownload);
  document.querySelector("dialog.tone-sheet")?.close();
  document.querySelector('.chat-live-alert')?.remove();
  stopCoachCamera();
  stopChatUpdates();
  const [route,id,from,sourceId,sourceTab] = page();
  document.body.dataset.scenery=route||'home';
  if (!adminSite && route==='moderation') {
    location.replace(accountWorkspace?'#home':'/');
    return;
  }

  if (adminProfilePage) {
    setWorkspaceDockVisible(false);
    nav.innerHTML='';
    document.querySelector('header a').href=adminProfileBack();
    if (!state.isAdmin) {
      view.innerHTML='<article><h1>Вход для администраторов</h1><p>Чтобы проверить анкеты тренеров, подтвердите почту администратора.</p><a class="button primary" href="/auth/start">Войти</a></article>';
      return;
    }
    view.innerHTML=`<p><a class="admin-profile-back" href="${adminProfileBack()}">← К списку</a></p><section class="admin-user-page"><p role="status">Загружаем анкету…</p></section>`;
    void run(()=>showAdminProfile(view.querySelector('.admin-user-page')));
    return;
  }
  const user = state.user;
  const account = state.account;
  if (!accountWorkspace && !coachApp && !adminSite && user?.role==='athlete' && (!route || route==='cabinet' || route==='home')) {
    location.replace(workspaceUrl + (route==='cabinet' ? location.hash : ''));
    return;
  }
  if (accountWorkspace && !adminSite) syncChatEvents(user?.needsAthleteProfile || user?.needsCoachProfile ? null : user);
  if (!accountWorkspace && !coachApp && route==='catalog') {
    location.replace('/account#catalog');
    return;
  }
  if (!coachApp && ['find','trainers'].includes(route)) {
    location.replace(route==='trainers' && user?.role==='athlete' ? '/account#catalog' : '#search');
    return;
  }
  document.body.toggleAttribute('data-coach-onboarding',coachApp && !!user?.needsCoachProfile);
  const coachCabinet=coachApp && !!user && !user.needsCoachProfile;
  if (coachCabinet && !accountWorkspace) {
    const coachRoutes=['activity','steps','home','cabinet','requests','chats','chat','profile','edit-profile','settings','notifications','moderation'];
    location.replace(workspaceUrl+(coachRoutes.includes(route)?location.hash:'#home'));
    return;
  }
  if(accountWorkspace && !adminSite){
    const headings={home:'Главная',activity:'Активность',chats:'Чаты',profile:'Профиль',settings:'Настройки'};
    const title=user && !id && Object.hasOwn(headings,route||'home') ? headings[route||'home'] : '';
    const brand=document.querySelector('body>header>div>a:first-child');
    if(brand){
      const label=brand.querySelector('strong');
      if(label)label.textContent=title||(coachApp?'Тренерская':'Свой темп');
      brand.setAttribute('aria-label',(coachApp?'Тренерская':'Свой темп')+' · На главную');
    }
    document.body.toggleAttribute('data-tab-title',!!title);
  }
  const sideMenu=user&&!adminSite&&(!coachApp||coachCabinet)?quickDrawer(route,id):'';
  const showWorkspaceNav=accountWorkspace && (user || state.isAdmin) && !(coachApp && user?.needsCoachProfile && !state.isAdmin);
  const focusedPage=!coachApp && ['search','catalog','trainer','book','requests','new-request','request','trail','events'].includes(route);
  setWorkspaceDockVisible(!!showWorkspaceNav && !focusedPage);
  nav.innerHTML = adminSite && !state.isAdmin ? '<a class="button" href="/auth/start">Войти</a>' : showWorkspaceNav
    ? workspaceNav(route)+sideMenu
    : coachApp && user?.needsCoachProfile ? '' : user && !coachApp ? sideMenu : account ? '<a class="button" href="/account#profile">Профиль</a><button data-logout>Выйти</button>' : coachApp ? '' :
    '<a class="button" href="/auth/start">Войти</a><a class="button primary" href="/auth/start?mode=register">Регистрация</a>';
  if (accountWorkspace) document.querySelector('header a')?.setAttribute('href',showWorkspaceNav?(adminSite?'#overview':'#home'):'/');
  void refreshNotifications();
  const accountRoute=['profile','edit-profile','settings','chat','chats','notifications','moderation','book'].includes(route);
  if (!accountWorkspace && accountRoute && (user || state.isAdmin)) {
    location.replace(workspaceUrl+location.hash);
    return;
  }
  if(showWorkspaceNav && !adminSite && user && route==='activity')return activityHub();
  if(showWorkspaceNav && !adminSite && user && route==='steps'){
    if(id!=='settings')return phoneWeekPage();
    location.replace(id==='settings'?'#settings':'#activity');
    return;
  }
  if (showWorkspaceNav && coachApp && !adminSite && route==='statistics') {
    view.innerHTML=coachActivityPage();
    initPulse(view);
    return;
  }
  if (!adminSite && !coachApp && ['activity','rewards','trail','slope','ranking','games','events'].includes(route)) {
    if(user && !accountWorkspace){location.replace(workspaceUrl+location.hash);return}
    if(!user && route!=='trail'){location.replace('/auth/start');return}
    void winterPage(view,route,!!user);
    return;
  }
  if (showWorkspaceNav && route==='home' && !adminSite && !user?.needsAthleteProfile && !user?.needsCoachProfile) { view.innerHTML=workspaceHome();  if (page()[1]==='map') {
      void showTrainerMap();
      window.scrollTo(0,0);
    } return; }
  if (accountWorkspace && adminSite && !state.isAdmin) {
    view.innerHTML='<article><h1>Вход для администраторов</h1><p>Чтобы проверить анкеты тренеров, подтвердите почту администратора.</p><a class="button primary" href="/auth/start">Войти</a></article>';
    return;
  }
  if (accountWorkspace && adminSite && ['chat','chats'].includes(route)) {
    if (!state.isAdmin) {
      view.innerHTML='<article><h1>Чаты пользователей</h1><p>Раздел доступен администраторам.</p><a class="button" href="/auth/start">Войти</a></article>';
      return;
    }
    if (route==='chat' && id && from) { openAdminChat(id,from); return; }
    view.innerHTML='<section class="chat-inbox" data-admin-chats><p role="status">Загружаем чаты…</p></section>';
    void run(()=>showAdminChats(view.querySelector('[data-admin-chats]')));
    return;
  }
  if (accountWorkspace && adminSite && state.isAdmin) {
    if (route==='support' && id) { openAdminChat('','',id,from||''); return; }
    if (route==='support') {
      view.innerHTML='<section class="chat-inbox" data-admin-support-list><p role="status">Загружаем обращения…</p></section>';
      const surface=view.firstElementChild;
      void run(()=>showAdminSupport(surface));
      chatTimer=window.setInterval(()=>{if(surface.isConnected && !document.hidden) void showAdminSupport(surface).catch(()=>{});},10000);
      return;
    }
    view.innerHTML='<section class="admin-workspace" data-moderation><p role="status">Загружаем данные…</p></section>';
    void run(()=>showModeration(view.querySelector('[data-moderation]'),route==='reviews'?'reviews':route==='users'?'users':'overview'));
    return;
  }

  if (showWorkspaceNav && route==='settings') {
    const options=(name,choices,selected)=>choices.map(([value,label])=>`<label>
      <input type="radio" name="${name}" data-workspace-${name} value="${value}" ${value===selected?'checked':''}><span>${label}</span></label>`).join('');
    view.innerHTML=`<section class="workspace-settings"><h1>Настройки</h1>
      ${rikoLauncher()}
      <article class="appearance-settings"><h2>Оформление</h2>
      <fieldset><legend>Тема</legend><div class="appearance-segments">${options('theme',[['system','Системная'],['light','Светлая'],['dark','Тёмная']],chosenTheme||'system')}</div></fieldset>
      <fieldset><legend>Размер текста</legend><div class="appearance-segments appearance-fonts">${options('text',[['normal','Обычный'],['large','Крупный'],['xlarge','Очень крупный']],chosenTextSize||'normal')}</div></fieldset>
      ${adminSite?'':[['snow','Падающий снег'],['mountains','Горный фон']].map(([key,title])=>`<label class="settings-toggle"><strong>${title}</strong><input type="checkbox" role="switch" data-sky="${key}" ${document.documentElement.hasAttribute('data-'+key)?'checked':''}></label>`).join('')}
      <label class="settings-toggle"><span><strong>Меньше анимации</strong><small>Убирает анимацию переходов и смены темы.</small></span><input type="checkbox" role="switch" data-workspace-motion ${limitMotion?'checked':''}></label>
      </article><h2>Звук и уведомления</h2>${pushSettingsPanel()}
      <article><h2>Чаты</h2>${toneSettings()}
        <label class="settings-toggle"><span><strong>Отправлять по Enter</strong><small>При выключении Enter добавляет новую строку.</small></span><input type="checkbox" role="switch" data-workspace-enter ${enterToSend?'checked':''}></label>
      </article>
      ${adminSite?'':`<h2>Аккаунт</h2>${coachApp?phoneAppNotice():''}<article class="app-home-card grouped-home-links">
      ${homeLink(workspaceIcons.profile,'Мой профиль','Личные данные и вход','#profile')}
      ${homeLink(workspaceIcons.chats,'Поддержка','Написать в чат','#chat/support')}</article>`}
      </section>`;
    void syncPushSettings();
    return;
  }
  if (accountWorkspace && route==='notifications' && user) {
    location.replace('#chat/support'); return;
  }
  if(accountWorkspace&&!adminSite&&!coachApp&&!user&&route==='home'&&id==='map'){
    view.innerHTML=workspaceHome();
    void showTrainerMap();
    return;
  }
  if (accountWorkspace && !coachApp && route==='catalog') {
    view.innerHTML=catalogPage();
    view.closest('main').scrollTop=0;
    updateCatalog();
    return;
  }
  if (accountWorkspace && !coachApp && !adminSite && !user && !account && route==='trainer' && directory().some(c=>c.id===id)) {
    view.innerHTML=trainerPage(id,from,sourceId,sourceTab);
    return;
  }
  if (accountWorkspace && !user && !account) {
    view.innerHTML=coachApp?`<article class="coach-sign-in"><h1>Кабинет тренера</h1>
      <div class="coach-landing-actions"><a class="button primary" href="/auth/start">Войти</a></div></article>`:
      '<article class="athlete-sign-in"><h1>Кабинет спортсмена</h1><a class="button primary" href="/auth/start">Войти</a></article>'; return;
  }
  if (coachApp && !user && !account) {
    view.innerHTML=coachHome();
    view.querySelectorAll('[data-tour]').forEach(button=>{
      button.onclick=()=>{
        view.querySelectorAll('[data-tour]').forEach(item=>item.setAttribute('aria-pressed',String(item===button)));
        view.querySelectorAll('[data-example]').forEach(item=>item.hidden=item.dataset.example!==button.dataset.tour);
      };
    });
    document.querySelectorAll('[data-trainer-section]').forEach(link=>{
      link.onclick=()=>document.getElementById(link.dataset.trainerSection)?.scrollIntoView({
        behavior:limitMotion||reducedMotion.matches?'instant':'smooth'
      });
    });
    return;
  }
  if (coachCabinet && route==='requests') { view.innerHTML=trainingRequestsPage(id); return; }
  if (coachCabinet && route==='profile') {
    renderProfile(id);
    return;
  }
  if (coachApp && user && (route==='edit-profile'||user.needsCoachProfile)) {
    view.innerHTML = state.coaches.some(coach=>coach.id===user.id && coach.samplePhoto)
      ? '<article><h1>Анкета тренера</h1><p>Это пример анкеты.</p></article>' : (user.needsCoachProfile?'':`<a class="button page-back" href="#profile">${backIcon} В профиль</a>`)+coachProfile();
    return;
  }
  if (accountWorkspace && !adminSite && route==='training' && user) {
    view.innerHTML=trainingDetailsPage(id,from);
    view.closest('main').scrollTop=0;
    return;
  }
  if (['chat','chats'].includes(route) && user && !user.needsAthleteProfile) {
    openChatPage(route==='chat'?id:'');
    return;
  }
  if (coachApp) {
    view.innerHTML = !user ? chooseRole(null) : route==='cabinet' ? cabinet(id) : workspaceHome();
    return;
  }
  if (route==='trainer') {
    view.innerHTML=trainerPage(id,from,sourceId,sourceTab);
    if(state.coaches.some(c=>c.id===id&&!c.samplePhoto)){
      const reviews=document.createElement('article');reviews.className='profile-feedback';view.append(reviews);loadFeedback(reviews,id);
    }
    if (state.coaches.some(coach=>coach.id===id && !coach.samplePhoto)) void api('profile-view',{id}).catch(()=>{});
    return;
  }
  if (route==='search') {
    if (!accountWorkspace && user?.role==='athlete') {
      location.replace(workspaceUrl+location.hash);
      return;
    }
    if (id==='sport' && from) {
      const sport=sportChoices().find(item=>encodeURIComponent(item)===from);
      if (sport) {
        if (sport==='Другое') {resetSearch('',true); location.replace('#search/custom');}
        else {resetSearch(sport); location.replace('#search/area');}
        return;
      }
    }
    const step=permittedSearchStep(id);
    if (id && step!==id) {
      location.replace(step?'#search/'+step:'#search');
      return;
    }
    view.innerHTML=searchPage(step);
    if (step==='results') renderSearchResults();
    else updateSearch();
    return;
  }
  if (!accountWorkspace && ((!user && !account) || (['', 'trainers', 'how', 'find', 'android', 'sports', 'checklist', 'faq'].includes(route)))) {
    if (!user && new URLSearchParams(location.search).has('auth')) {
      view.innerHTML = '<a class="button primary" href="/auth/start">Повторить вход</a>';
    } else {
      view.innerHTML = landing();
      revealLandingTrainers();
      const section = ['how','android','sports','checklist','faq'].includes(route) && document.getElementById(route);
      if (section) section.scrollIntoView();
      else window.scrollTo(0,0);
    }
    return;
  }
  if (account && !user) { view.innerHTML=chooseRole(id); return; }
  if (user.needsAthleteProfile || (!coachApp && (['profile','settings'].includes(route) || accountWorkspace && !route))) {
    renderProfile(id);
    return;
  }
  if (route==='new-request' && user.role==='athlete') {
    view.innerHTML=trainingRequestPage(id);
    if (id==='trainers') updateRequestTrainers(requestDraft());
    return;
  }
  if (route==='request' && user.role==='athlete') {
    view.innerHTML=requestDetail(id,from);
    const request = state.trainingRequests?.find(item=>item.id===id);
    if (request && from==='trainers') updateRequestTrainers(request);
    return;
  }
  if (route==='requests') { view.innerHTML=trainingRequestsPage(); return; }
  view.innerHTML = route==='book'&&user.role==='athlete'?book(id):cabinet(id);
  const schedule=view.querySelector('.booking-schedule');
  if(schedule) setupBookingSchedule(schedule);
}
function move(hash) {
  if (location.hash===hash) render(); else location.hash=hash;
}
async function run(task) {
  notice.textContent='';
  try { await task(); } catch(error) { notice.textContent=error.message; notice.scrollIntoView({block:'nearest'}); }
}
async function encodePhoto(file, documentImage=false) {
  if (file.size > 10 * 1024 * 1024 || !['image/jpeg','image/png','image/webp'].includes(file.type)) {
    throw new Error('Выберите JPG, PNG или WebP до 10 МБ');
  }
  let image,url;
  try { image=await createImageBitmap(file); }
  catch {
    url=URL.createObjectURL(file);
    image=new Image();
    image.src=url;
    try { await image.decode(); }
    catch { URL.revokeObjectURL(url); throw new Error('Не удалось открыть изображение'); }
  }
  try {
    const canvas = document.createElement('canvas');
    const side = Math.min(image.width,image.height);
    const scale = Math.min(1,1100/Math.max(image.width,image.height));
    canvas.width = documentImage?Math.max(1,Math.round(image.width*scale)):512;
    canvas.height = documentImage?Math.max(1,Math.round(image.height*scale)):512;
    const context = canvas.getContext('2d',{alpha:false});
    context.fillStyle = '#ffffff';
    context.fillRect(0,0,canvas.width,canvas.height);
    if (documentImage) context.drawImage(image,0,0,canvas.width,canvas.height);
    else context.drawImage(image,(image.width-side)/2,(image.height-side)/2,side,side,0,0,512,512);
    const encoded = encodePortrait(canvas,documentImage ? .82 : .86);
    if (encoded.length>390000) throw new Error('Изображение слишком большое. Попробуйте другое.');
    return encoded;
  } finally { image.close?.(); if (url) URL.revokeObjectURL(url); }
}
const coachPhotoState = new WeakMap();
let cameraStream, cameraRequest=0;
function encodePortrait(canvas,quality=.86) {
  let webp='';
  try { webp=canvas.toDataURL('image/webp',quality); } catch {}
  const data=webp.startsWith('data:image/webp;base64,')?webp:canvas.toDataURL('image/jpeg',.84);
  const photo=data.split(',')[1];
  if (!photo || photo.length>390000) throw new Error('Фото слишком большое. Попробуйте другое.');
  return photo;
}
function setCoachPhoto(form,photo) {
  const preview = form.querySelector('#photo-preview');
  coachPhotoState.set(form,photo);
  preview.src='data:image/'+(photo.startsWith('/9j/')?'jpeg':'webp')+';base64,'+photo;
  preview.hidden=false;
  form.querySelector('#photo-placeholder').hidden=true;
  form.querySelector('[data-photo-status]').textContent='Фото добавлено';
}
let cameraScanTimer;
let readCameraFrame;
function stopCoachCamera() {
  cameraRequest++;
  clearInterval(cameraScanTimer);
  readCameraFrame=undefined;
  cameraStream?.getTracks().forEach(track=>track.stop());
  cameraStream=null;
}
window.addEventListener('pagehide',stopCoachCamera);
async function openProfileCamera(dialog) {
  const status=dialog.querySelector('[data-camera-status]');
  const video=dialog.querySelector('video');
  const capture=dialog.querySelector('[data-camera-capture]');
  capture.disabled=true;
  dialog.dataset.face='loading';
  status.textContent='Запрашиваем доступ к камере…';
  dialog.showModal();
  const request=++cameraRequest;
  dialog.addEventListener('close',stopCoachCamera,{once:true});
  try {
    if (!navigator.mediaDevices?.getUserMedia) throw new Error();
    const stream=await navigator.mediaDevices.getUserMedia({video:{facingMode:'user'},audio:false});
    if (request!==cameraRequest || !dialog.open || !dialog.isConnected) {stream.getTracks().forEach(track=>track.stop()); return;}
    cameraStream=stream;
    video.srcObject=stream;
    await video.play();
    if (request!==cameraRequest || !dialog.open) return;
    status.textContent='Загружаем проверку кадра…';
    const {createFaceFrameReader}=await import('/assets/profile-face-detector.js');
    if (request!==cameraRequest || !dialog.open) return;
    readCameraFrame=createFaceFrameReader();
    const check=()=>{
      if (request!==cameraRequest || !dialog.open) return;
      try { updateCameraFrame(dialog,readCameraFrame(video)); }
      catch {
        stopCoachCamera();
        updateCameraFrame(dialog,'unavailable');
      }
    };
    cameraScanTimer=setInterval(check,260);
    check();
  } catch {
    if (request!==cameraRequest) return;
    stopCoachCamera();
    if (dialog.open) updateCameraFrame(dialog,'unavailable');
  }
}
function updateCameraFrame(dialog,face) {
  if (dialog.dataset.face===face) return;
  const messages={
    missing:'Лицо не видно. Посмотрите в камеру.',
    adjust:'Лицо видно частично или смещено. Можно сделать фото или выровнять кадр.',
    ready:'Лицо в круге. Можно сделать фото.',
    unavailable:'Камера или проверка кадра недоступна. Выберите фото из файлов.'
  };
  dialog.dataset.face=face;
  dialog.querySelector('[data-camera-capture]').disabled=face!=='ready' && face!=='adjust';
  dialog.querySelector('[data-camera-status]').textContent=messages[face];
}
function cameraPortrait(dialog) {
  const video=dialog.querySelector('video');
  const face=readCameraFrame?.(video);
  if (!face) return;
  updateCameraFrame(dialog,face);
  if (face==='missing') return;
  const side=Math.min(video.videoWidth,video.videoHeight);
  if (!side) return;
  const crop=side*.82;
  const canvas=document.createElement('canvas');
  canvas.width=canvas.height=512;
  const context=canvas.getContext('2d');
  context.translate(512,0);
  context.scale(-1,1);
  context.drawImage(video,(video.videoWidth-crop)/2,(video.videoHeight-crop)/2,crop,crop,0,0,512,512);
  return encodePortrait(canvas);
}
function captureCoachPhoto(form) {
  const dialog=form.querySelector('dialog');
  const photo=cameraPortrait(dialog);
  if (!photo) return;
  form.querySelector('#coach-photo').value='';
  setCoachPhoto(form,photo);
  dialog.close();
}
function coachHasPhoto(form) {
  const card=form.querySelector('[data-existing-photo]');
  if (coachPhotoState.has(form) || card.dataset.existingPhoto==='true') return true;
  form.querySelector('[data-photo-status]').textContent='Добавьте фото, чтобы продолжить.';
  form.querySelector('[data-pick-photo]').focus();
  return false;
}
document.addEventListener('input',event=>{
  if (event.target.id==='catalog-metro') { catalogStops=[];updateCatalog(true); return; }
  const field = event.target;
  if (field.form?.dataset.form==='search-custom-sport') field.setCustomValidity('');
  if (field.hasAttribute('data-sport-query')) {
    const picker=field.closest('[data-sport-picker]');
    const mode=picker.dataset.sportPicker;
    picker.querySelector('.sport-options').innerHTML=sportOptions(mode,field.value,mode==='coach'?field.value:filter.sport);
    picker.querySelector('.sport-options').scrollTop=0;
    return;
  }
  if (field.id==='metro-query') {
    document.querySelector('#metro-options').innerHTML=renderMetroStations(field.value);
    return;
  }
  if (field.form?.dataset.form==='training-request') requestDraft()[field.name] = field.value;
  if (event.target.id!=='radius') return;
  filter.radius=Number(event.target.value);
  if (filter.center) rememberArea();
  updateSearch();
});
document.addEventListener('change', event=>{
  if (['catalog-sport','catalog-order'].includes(event.target.id)) { updateCatalog(true); return; }
  const {id,value}=event.target;
  if (event.target.hasAttribute('data-workspace-motion')) {
    limitMotion=event.target.checked;
    document.documentElement.toggleAttribute('data-limit-motion',limitMotion);
    try { localStorage.setItem('svoy-limit-motion',String(limitMotion)); } catch {}
    return;
  }
  if (event.target.hasAttribute('data-workspace-enter')) {
    enterToSend=event.target.checked;
    try { localStorage.setItem('svoy-enter-to-send',String(enterToSend)); } catch {}
    return;
  }
  if (event.target.hasAttribute('data-workspace-theme')) { setTheme(value); return; }
  if (event.target.hasAttribute('data-workspace-text')) {
    document.querySelector('.text-change-preview')?.remove();
    if(!limitMotion && !reducedMotion.matches && Element.prototype.animate){
      const preview=document.createElement('div');
      preview.className='text-change-preview';
      preview.setAttribute('aria-hidden','true');
      preview.style.background='#000';
      document.body.append(preview);
      const fade=preview.animate([{opacity:0},{opacity:1,offset:.4},{opacity:1,offset:.55},{opacity:0}],{duration:480,easing:'ease-in-out'});
      fade.onfinish=fade.oncancel=()=>preview.remove();
      setTimeout(()=>{if(preview.isConnected)document.documentElement.dataset.workspaceText=value},205);
    }else document.documentElement.dataset.workspaceText=value;
    chosenTextSize=value;
    try { localStorage.setItem('svoy-text-size',value); } catch {}
    return;
  }
  if (id==='athlete-photo') {
    const input=event.target;
    const file=input.files[0];
    input.value='';
    if(file) void previewAvatar(input,file);
    return;
  }
  if (id==='coach-certificate') {
    const files=[...event.target.files];
    event.target.form.querySelector('[data-certificate-status]').textContent=files.length?files.map(file=>file.name).join(', '):'До трёх фото.';
    return;
  }
  if (id==='coach-photo') {
    const file = event.target.files[0];
    const form = event.target.form;
    if (!file) return;
    const status=form.querySelector('[data-photo-status]');
    status.textContent='Подготавливаем фото…';
    encodePhoto(file).then(photo=>{
      if (form.isConnected && event.target.files[0]===file) setCoachPhoto(form,photo);
    }).catch(error=>{
      if (form.isConnected && event.target.files[0]===file) status.textContent=error.message;
    });
    return;
  }
  if (id==='request-trainer-sport' || id==='request-trainer-metro') {
    const [route,requestId] = page();
    const request = route==='new-request' ? requestDraft() : state.trainingRequests?.find(item=>item.id===requestId);
    if (!request) return;
    requestTrainerFilter(request)[id==='request-trainer-sport'?'sport':'metro']=value;
    updateRequestTrainers(request);
    return;
  }
  if (event.target.name==='travel-direction') {
    filter.direction=value;
    if (filter.center) rememberArea();
  }
  else return;
  updateSearch();
});
function bookingInput(element) {
  const box=element.closest('[data-booking]');
  return {id:box.dataset.booking,version:Number(box.dataset.version)};
}
function showCoachStep(form,index) {
  const steps = [...form.querySelectorAll('[data-coach-step]')];
  form.dataset.step=String(index);
  steps.forEach((step,i)=>step.hidden=i!==index);
  form.querySelector('progress').value=index+1;
  form.querySelector('[data-coach-position]').textContent=`Шаг ${index+1} из ${steps.length}`;
  form.querySelector('[data-coach-back]').hidden=index===0;
  form.querySelector('[data-coach-next]').hidden=index===steps.length-1;
  form.querySelector('[data-coach-save]').hidden=index!==steps.length-1;
  steps[index].querySelector('h2').focus({preventScroll:true});
  if (coachApp && matchMedia('(max-width:680px)').matches) window.scrollTo({top:0,behavior:'instant'});
  animateScreen(steps[index]);
}
const coachFields = step => [...step.querySelectorAll('input,select,textarea')].map(field=>{
  if (field.hasAttribute('data-russian-name')) {
    const value=field.value.trim();
    const valid=/^[А-Яа-яЁё]+(?:[ -][А-Яа-яЁё]+)*$/.test(value) || (field.name==='patronymic' && /^[-–—]$/.test(value));
    field.setCustomValidity(!value?'Заполните это поле.':valid?'':field.name==='patronymic'?'Введите отчество русскими буквами или поставьте прочерк.':'Используйте русские буквы, пробелы или дефисы.');
  }
  return field;
});
async function advanceCoach(form) {
  const index = Number(form.dataset.step);
  const step = form.querySelectorAll('[data-coach-step]')[index];
  if(step.querySelector('[data-stops]')&&!form.elements.place.value){openStops(step.querySelector('[data-stops]'));return;}
  if (!coachFields(step).every(field=>field.reportValidity())) return;
  if (step.querySelector('#coach-photo') && !coachHasPhoto(form)) return;
  showCoachStep(form,index+1);
}
document.addEventListener('submit',event=>{
  const form=event.target;
  if (form.matches('.admin-booking-editor-head[method=dialog]')) return;
  if(form.matches('[data-finder]')){
    event.preventDefault();
    const q=form.querySelector('input').value.trim();
    startCatalog(q && directory().some(c=>matchTrainer(c,q))?q:'');
    return;
  }
  if (form.dataset.form==='search-custom-sport') {
    event.preventDefault();
    const name=form.elements.sport.value.trim();
    if (name.length<2) {form.elements.sport.setCustomValidity('Введите название спорта.'); form.elements.sport.reportValidity(); return;}
    resetSearch(name,true);
    move('#search/area');
    return;
  }
  event.preventDefault();
  if (form.dataset.form==='chat-message') {
    if (form.dataset.sending) return;
    const field=form.elements.text;
    const text=field.value.trim();
    if (!text) return;
    const panel=form.closest('[data-chat-peer]');
    const status=panel.querySelector('[data-chat-status]');
    const button=form.querySelector('button');
    form.dataset.sending='true';
    button.disabled=true;
    status.textContent='';
    const draft=text;
    if (form.dataset.retryText!==draft) {
      form.dataset.messageId=crypto.randomUUID();
      form.dataset.retryText=draft;
    }
    const peer=panel.dataset.chatPeer;
    const submitted=chatDrafts.get(peer);
    void api(peer===supportContact.id?'support':'chat/send',{peer,text,id:form.dataset.messageId}).then(()=>{
      if(submitted?.text.trim()===text && submitted===chatDrafts.get(peer)) chatDrafts.delete(peer);
      if (field.value.trim()===text) {
        field.value='';
      }
      delete form.dataset.messageId;
      delete form.dataset.retryText;
      return updateChat(panel);
    }).catch(error=>{status.textContent=error.message;}).finally(()=>{
      delete form.dataset.sending;
      syncChatComposer(form);
    });
    return;
  }
  if (form.dataset.form==='coach') {
    const steps = [...form.querySelectorAll('[data-coach-step]')];
    if (Number(form.dataset.step)<steps.length-1) { run(()=>advanceCoach(form)); return; }
    if (!coachPhotoState.has(form) && form.querySelector('[data-existing-photo]').dataset.existingPhoto!=='true') {
      showCoachStep(form,1); coachHasPhoto(form); return;
    }
    for (const [index,step] of steps.entries()) {
      const invalid = coachFields(step).find(field=>!field.checkValidity());
      if (invalid) {
        showCoachStep(form,index);
        invalid.reportValidity();
        return;
      }
    }
  }
  const fields=Object.fromEntries(new FormData(form));
  if('metroStops' in fields){
    fields.metroStops=JSON.parse(fields.metroStops);
    if(!fields.metroStops.length && form.dataset.form!=='athlete' && form.dataset.form!=='admin-profile-details'){
      const trigger=form.querySelector('[data-stops]');
      if(trigger.closest('[data-coach-step]'))showCoachStep(form,[...form.querySelectorAll('[data-coach-step]')].indexOf(trigger.closest('[data-coach-step]')));
      openStops(trigger);return;
    }
  }
  const button = event.submitter || form.querySelector('[data-coach-save],button[type=submit]') || form.querySelector('button');
  button.disabled = true;
  run(async()=>{
    try {
      if (form.dataset.form==='admin-chat-send') {
        const panel=form.closest('.chat-panel');
        if (panel.dataset.adminSupport) {
          await api('moderation/respond',{id:panel.dataset.reportId,supportUser:panel.dataset.adminSupport,text:fields.text});
        } else {
          await api('moderation/chat/send',{peer:panel.dataset.chatPeer,athlete:panel.dataset.adminAthlete,text:fields.text});
        }
        form.reset();
        await loadAdminChat(panel);
        return;
      }
      if (form.dataset.form==='admin-profile') {
        const action=button.value;
        if (action==='archive' && !window.confirm('Убрать анкету из поиска и сохранить её в архиве?')) return;
        const feedback=form.querySelector('[data-profile-result]');
        if (feedback) feedback.textContent='';
        let result;
        try { result=await api('moderation/profile',{id:form.dataset.id,action,role:form.dataset.role,version:Number(form.dataset.version)}); }
        catch(error) { if (!feedback) throw error; feedback.textContent=error.message; return; }
        if (action==='add' && result?.id) location.assign(adminProfileHref(result.id));
        else render();
        return;
      }
      if (form.dataset.form==='admin-booking') {
        const action=button.value;
        if (action==='cancel' && !window.confirm('Отменить тренировку и уведомить обоих участников?')) return;
        const panel=form.closest('.admin-chat-panel');
        const feedback=form.querySelector('[data-booking-result]');
        if (feedback) feedback.textContent='';
        try {
          await api('moderation/booking',{id:form.dataset.id,version:Number(form.dataset.version),action,
            reason:fields.reason,time:(fields.slotDay?fields.slotDay+'T'+fields.slotStart:fields.time)+'+03:00',details:fields.details,requestedBy:fields.requestedBy});
          if (panel) {
            panel.querySelector('[data-admin-booking-editor]').close();
            await loadAdminChat(panel);
          } else {
            render();
          }
        } catch (error) {
          if (!feedback) throw error;
          feedback.textContent=error.message;
        }
        return;
      }
      if (form.dataset.form==='admin-registration') {
        const output=form.querySelector('[data-registration-result]');
        output.textContent='';
        let mailChallenge;
        try {
          ({mailChallenge}=await api('moderation/registration',{email:fields.email,
            profile:{firstName:fields.firstName,lastName:fields.lastName,username:fields.username}}));
        } catch (error) {
          output.textContent=error.message||'Не удалось отправить код. Попробуйте ещё раз.';
          return;
        }
        if (!mailChallenge?.challengeId) { output.textContent='Сервер не вернул ссылку регистрации. Попробуйте ещё раз.'; return; }
        const url=new URL('/registration-help.html',location.origin);
        url.hash=new URLSearchParams({challenge:mailChallenge.challengeId});
        const link=document.createElement('a');
        link.href=url.href;
        link.textContent='Ссылка для завершения регистрации';
        const copy=document.createElement('button');
        copy.type='button';
        copy.textContent='Скопировать ссылку';
        copy.onclick=async()=>{
          try { await navigator.clipboard.writeText(url.href); copy.textContent='Ссылка скопирована'; }
          catch { copy.textContent='Скопируйте адрес ссылки вручную'; }
        };
        output.append('Код отправлен на почту. Передайте пользователю ссылку для завершения регистрации. ', link, ' ', copy);
        return;
      }
      if (form.dataset.form==='admin-manage-account') {
        const action=form.dataset.action;
        const feedback=form.querySelector('[data-account-result]');
        feedback.textContent='';
        if (action==='delete' && !window.confirm('Удалить аккаунт? Его анкеты и переписки исчезнут у всех участников.')) return;
        try {
          await api('moderation/manage-account',{...fields,action,id:form.dataset.id,...(action==='delete'?{confirm:'УДАЛИТЬ'}:{})});
          if (action==='delete') {
            location.assign(adminProfileBack());
          } else {
            feedback.textContent='Основная почта обновлена.';
          }
        } catch (error) {
          feedback.textContent=error.message;
        }
        return;
      }
      if (form.dataset.form==='admin-profile-details') {
        const status=form.querySelector('[data-profile-save-status]');
        const saveButton=form.querySelector('button[type="submit"], button:not([type])');
        status.textContent='';
        const place=form.elements.namedItem('place');
        const stops=form.elements.namedItem('metroStops');
        const stopsChanged=stops && stops.value!==stops.dataset.initialValue;
        if (!place || !stopsChanged) {
          delete fields.place; delete fields.stationLine; delete fields.metroStops;
        }
        for (const key of ['birthDate','birthYear','goal','preparation','sport','specialty','skills','workHistory','years','price','travel','certificates']) {
          const control=form.elements.namedItem(key);
          if (control && control.value === control.defaultValue) delete fields[key];
        }
        for (const key of ['birthYear','years','price','travel']) {
          if (fields[key] === '') delete fields[key];
          else if (fields[key] !== undefined) fields[key] = Number(fields[key]);
        }
        saveButton.disabled=true;
        status.textContent='Сохраняем данные…';
        try {
          await api('moderation/profile-details',{...fields,id:form.dataset.id});
          await render();
          notice.textContent='Данные профиля сохранены.';
        } catch(error) {
          status.textContent=error.message||'Не удалось сохранить данные. Попробуйте ещё раз.';
          saveButton.disabled=false;
        }
        return;
      }
      if (form.dataset.form==='admin-account-ban') {
        const banned=form.dataset.banned==='true';
        if (banned && !window.confirm('Заблокировать аккаунт и все его профили?')) return;
        await api('moderation/account',{id:form.dataset.id,banned});
        render();
        return;
      }
      if (form.dataset.form.startsWith('moderation-')) {
        const mode=form.dataset.form;
        const feedback=form.querySelector('[data-review-result]');
        if (feedback) feedback.textContent='';
        try {
          await api('moderation/'+mode.slice('moderation-'.length),{id:form.dataset.id,version:Number(form.dataset.version),text:fields.text,
            decision:event.submitter?.value,documentsChecked:fields.documentsChecked==='on'});
        } catch (error) {
          if (!feedback) throw error;
          feedback.textContent=error.message;
          return;
        }
        await refresh(); render(); return;
      }
      if (form.dataset.form==='athlete') {
        const wasIncomplete=state.user.needsAthleteProfile;
        if(!fields.birthDate)delete fields.birthDate;
        await api('athlete',fields); await refresh();
        if (accountWorkspace && wasIncomplete && page()[0]!=='chat') location.assign(workspaceUrl+'#home');
        else if(accountWorkspace && page()[0]==='profile')move('#profile');
        else if(accountWorkspace || page()[0]==='book')move(location.hash);else location.assign(workspaceUrl+'#home');
        return;
      }
      if (form.dataset.form==='coach') {
        const {certificate,...profile} = fields;
        const photos=[...form.elements.certificate.files];
        if(photos.length>3) throw new Error('Выберите до трёх фотографий грамот.');
        const certificatePhotos=[];
        for(const file of photos) certificatePhotos.push(await encodePhoto(file,true));
        await api('coach',{...profile,groupTraining:!!fields.groupTraining,photo:coachPhotoState.get(form),
          certificatePhotos:photos.length?certificatePhotos:undefined,
          years:Number(fields.years),price:Number(fields.price),travel:Number(fields.travel)});
        await refresh();
        if(accountWorkspace) move('#home'); else location.assign(workspaceUrl+'#home');
        return;
      }
      if (form.dataset.form==='edit-request') {
        await api('training-requests/manage',{...fields,id:form.dataset.id,action:'edit',budget:Number(fields.budget)});
        await refresh(); render(); return;
      }
      if (form.dataset.form==='training-request') {
        await api('training-requests',{...fields,budget:Number(fields.budget)});
        requestTrainerFilters.delete(requestDraft().id);
        requestDrafts.delete(state.user.id);
        await refresh(); move('#requests'); return;
      }
      const time=(fields.slotDay?fields.slotDay+'T'+fields.slotStart:fields.time)+'+03:00';
      if (form.dataset.form==='training-offer') {
        await api('training-requests/offer',{id:form.dataset.id,time,price:Number(fields.price)}); await refresh(); render(); return;
      }
      if (form.dataset.form==='book') {
        const coach=state.coaches.find(c=>c.id===form.dataset.id);
        const durationMinutes=Number(fields.durationMinutes);
        const total=coach.negotiable?Number(fields.offer):Math.ceil(coach.price*durationMinutes/60);
        if(form.dataset.sending)return;
        form.dataset.sending='true';
        form.inert=true;
        button.textContent='Отправляем…';
        try{
          const booking=await api('bookings',{group:fields.format==='group',coachId:form.dataset.id,total,proposedPrice:!!coach.negotiable,durationMinutes,time});
          if(!form.isConnected)return;
          if(booking?.id){
            state.bookings=[booking,...(state.bookings||[]).filter(b=>b.id!==booking.id)];
            location.replace('#book/'+encodeURIComponent(coach.id)+'/sent/'+encodeURIComponent(booking.id));
          }else{
            move('#cabinet');
            await refresh();render();
          }
          return;
        }catch(error){
          delete form.dataset.sending;
          form.inert=false;
          button.textContent='Отправить заявку';
          if(error.status===409)form.dispatchEvent(new Event('recheck'));
          throw error;
        }
      }
      else await api('respond',{...bookingInput(form),action:'propose',time,price:Number(fields.price)});
      await refresh(); move('#cabinet');
    } finally { button.disabled=false; }
  });
});
document.addEventListener('click',event=>{
  const startSearch=event.target.closest('[data-start-search]');
  if (startSearch) {
    resetSearch();
    if (startSearch.href===location.href) {event.preventDefault(); render(); return;}
  }
  const menu=document.querySelector('.athlete-drawer');
  if(menu?.open){
    const bounds=menu.getBoundingClientRect();
    const outside=event.target===menu && (event.clientX<bounds.left||event.clientX>bounds.right||event.clientY<bounds.top||event.clientY>bounds.bottom);
    if(outside||event.target.closest('.drawer-links a,[data-close-menu]'))menu.close();
  }
  const openMenu=event.target.closest('[data-open-menu]');
  if (openMenu && menu && !menu.open) {
    menu.addEventListener('close',()=>openMenu.setAttribute('aria-expanded','false'),{once:true});
    menu.showModal();
    menu.querySelector('.drawer-links').scrollTop=0;
    openMenu.setAttribute('aria-expanded','true');
    return;
  }
  const button=event.target.closest('button')||event.target.closest('.athlete-avatar-edit')?.querySelector('[data-avatar-options]');
  if (!button) return;
  if (button.hasAttribute('data-avatar-options')) {
    const dialog=button.closest('.athlete-avatar-tools').querySelector('.photo-picker');
    const preview=dialog.querySelector('.photo-preview');
    const original=preview.innerHTML;
    dialog.onclose=()=>{
      preview.innerHTML=original;
      dialog.querySelector('p').textContent='JPG, PNG или WebP до 10 МБ';
      dialog.querySelector('[data-photo-save]').hidden=true;
      dialog.querySelector('[data-remove-athlete-photo]')?.removeAttribute('hidden');
      dialog.querySelector('[data-avatar-gallery] span:last-child').textContent='Выбрать файл';
      dialog.photo=null;
    };
    dialog.showModal();
    return;
  }
  if (button.hasAttribute('data-photo-close')) { button.closest('dialog').close(); return; }
  if (button.hasAttribute('data-photo-save')) {
    const dialog=button.closest('dialog');
    if(dialog.photo){ dialog.close(); void saveAthleteAvatar(button,null,dialog.photo); }
    return;
  }
  if (button.hasAttribute('data-avatar-gallery')) {
    button.closest('.athlete-avatar-tools').querySelector('#athlete-photo').click();
    return;
  }
  if (button.hasAttribute('data-avatar-camera')) {
    button.closest('dialog').close();
    void openProfileCamera(button.closest('.athlete-profile-sheet').querySelector('.avatar-camera-dialog'));
    return;
  }
  if (button.hasAttribute('data-remove-athlete-photo')) { if(confirm('Удалить фото профиля?')) { button.closest('dialog').close(); void saveAthleteAvatar(button); } return; }
  if (button.hasAttribute('data-test-push')) {
    void playMessageSound();
    return;
  }
  if (button.hasAttribute('data-push-settings')) { void togglePushSettings(button); return; }
  const {action}=button.dataset;
  if (button.hasAttribute('data-pick-certificate')) { button.form.querySelector('#coach-certificate').click(); return; }
  if (button.hasAttribute('data-pick-photo')) { button.form.querySelector('#coach-photo').click(); return; }
  if (button.hasAttribute('data-open-camera')) { void openProfileCamera(button.form.querySelector('dialog')); return; }
  if (button.hasAttribute('data-camera-cancel')) { button.closest('dialog').close(); return; }
  if (button.hasAttribute('data-camera-capture')) {
    try {
      if (button.hasAttribute('data-athlete-capture')) {
        const dialog=button.closest('dialog');
        const photo=cameraPortrait(dialog);
        if (photo) { dialog.close(); void saveAthleteAvatar(button,null,photo); }
      } else captureCoachPhoto(button.form);
    } catch(error) { button.closest('dialog').querySelector('[data-camera-status]').textContent=error.message; }
    return;
  }
  if (button.hasAttribute('data-coach-back')) { showCoachStep(button.form,Number(button.form.dataset.step)-1); return; }
  if (button.hasAttribute('data-coach-next')) {
    button.disabled=true;
    run(async()=>{try {await advanceCoach(button.form);} finally {button.disabled=false;}});
    return;
  }
  if (button.dataset.metroStation!==undefined) {
    const index=button.dataset.metroStation;
    const station=metroStations[Number(index)];
    setSearchPoint(station.slice(1,3),index);
    document.querySelector('[data-stops=area]').textContent='По геолокации';
  } else if (button.hasAttribute('data-sport-choice')) {
    const picker=button.closest('[data-sport-picker]');
    const sport=button.dataset.sportChoice;
    const input=picker.querySelector('[data-sport-query]');
    if (picker.dataset.sportPicker==='coach') {
      input.value=sport;
    } else {
      filter.sport=sport;
      filter.customSport=false;
      document.querySelector('.search-step-label').textContent='Шаг 1 из '+(sport==='Другое'?4:3);
      const next=document.querySelector('[data-next-area]');
      next.disabled=false;
      next.innerHTML=sportNextLabel();
    }
    picker.querySelectorAll('[data-sport-choice]').forEach(option=>option.setAttribute('aria-pressed',String(option===button)));
  } else if (button.hasAttribute('data-next-area')) {
    if (filter.sport==='Другое' || filter.customSport) {resetSearch('',true); move('#search/custom');}
    else if (filter.sport) {resetSearch(filter.sport); move('#search/area');}
  } else if (button.hasAttribute('data-next-radius')) {
    if (filter.center && filter.progress>=1) {filter.progress=2; rememberArea(); move('#search/radius');}
  } else if (button.hasAttribute('data-next-results')) {
    if (filter.center && filter.progress>=2) {filter.progress=3; rememberArea(); move('#search/results');}
  } else if (button.dataset.relatedSport) {
    filter.sport=button.dataset.relatedSport;
    rememberArea();
    renderSearchResults();
  } else if (button.dataset.chooseRole) {
    button.disabled = true;
    run(async()=>{
      try {
        const profile = await api('role',{role:button.dataset.chooseRole});
        const coachId = page()[1];
        const fromTrainer = state.coaches.some(coach=>coach.id===coachId);
        await refresh();
        move(fromTrainer ? (profile.role==='athlete'?(page()[2]==='chat'?'#chat/':'#book/'):'#trainer/')+encodeURIComponent(coachId) : profile.role==='coach'?'#cabinet':'#search');
      } finally { button.disabled=false; }
    });
  } else if (button.hasAttribute('data-refresh')) {
    run(async()=>{ await refresh(); render(); });
  } else if (button.hasAttribute('data-logout')) {
    run(async()=>{
      const subscription=supportsPush()?await navigator.serviceWorker.getRegistration()
        .then(registration=>registration?.pushManager.getSubscription()).catch(()=>null):null;
      await api('logout',{pushEndpoint:subscription?.endpoint});
      chatListCache=undefined;
      signInAccountRequest=undefined;
      if (subscription) await subscription.unsubscribe().catch(()=>{});
      pushEnabled=false;
      syncedPushEndpoint=undefined;
      rememberPushOwner(null);
      await refresh();
      if(accountWorkspace) location.assign('/'); else move('');
    });
  } else if (button.dataset.closeRequest) {
    button.disabled=true;
    run(async()=>{
      try { await api('training-requests/manage',{id:button.dataset.closeRequest,action:'close'}); await refresh(); render(); }
      finally { button.disabled=false; }
    });
  } else if (action) {
    button.disabled=true;
    run(async()=>{
      try { await api('respond',{...bookingInput(button),action}); await refresh(); render(); }
      finally { button.disabled=false; }
    });
  }
});
// Update the hash without triggering a separate browser jump before scrolling.
view.addEventListener('click', event => {
  const link = event.target.closest('.athlete-section-nav a[href^="#"]');
  if (!link || event.defaultPrevented || event.button !== 0 ||
      event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return;
  const section = document.getElementById(link.hash.slice(1));
  if (!section) return;
  event.preventDefault();
  if (location.hash !== link.hash) history.pushState(null, '', link.hash);
  section.setAttribute('tabindex', '-1');
  section.focus({preventScroll: true});
  section.scrollIntoView({behavior: limitMotion || reducedMotion.matches ? 'instant' : 'smooth', block: 'start'});
});

window.addEventListener('hashchange',event=>{
  if(accountWorkspace && location.hash.startsWith('#chat/') && !history.state?.chatOrigin){
    const origin=new URL(event.oldURL).hash;
    if(!origin.startsWith('#chat/'))history.replaceState({...history.state,chatOrigin:origin},'');
  }
  notice.textContent='';
  const [route]=page();
  const landingSection=!accountWorkspace && ['','how','android','sports','checklist','faq'].includes(route);
  if (landingSection && view.querySelector('.svoy-public-main')) {
    const behavior = limitMotion || reducedMotion.matches ? 'instant' : 'smooth';
    if (route) document.getElementById(route)?.scrollIntoView({behavior});
    else window.scrollTo({top:0,behavior});
    return;
  }
  render();
  if (accountWorkspace) { view.closest('main').scrollTop=0;window.scrollTo({top:0,behavior:'instant'}); }
  else if (!view.querySelector('.svoy-public-main') || !route) window.scrollTo({top:0,behavior:'instant'});
  easeTabChange(event);
});
run(async()=>{
  const metroReady=fetch('/metro.json').then(response=>response.json()).then(data=>{
    // Moscow rail lines supplement the metro-only API directory.
    const rail=[["Москва-Сити",55.7473,37.5322,"МЦК","CC4C6E"],["Шелепиха",55.7575,37.5256,"МЦК","CC4C6E"],["Окружная",55.848889,37.571111,"МЦК","CC4C6E"],["Владыкино",55.847222,37.591944,"МЦК","CC4C6E"],["Ботанический сад",55.845556,37.640278,"МЦК","CC4C6E"],["Ростокино",55.839444,37.667778,"МЦК","CC4C6E"],["Белокаменная",55.83,37.700556,"МЦК","CC4C6E"],["Бульвар Рокоссовского",55.817222,37.736944,"МЦК","CC4C6E"],["Локомотив",55.803219,37.745742,"МЦК","CC4C6E"],["Измайлово",55.788611,37.742778,"МЦК","CC4C6E"],["Соколиная Гора",55.77,37.745278,"МЦК","CC4C6E"],["Шоссе Энтузиастов",55.758633,37.748477,"МЦК","CC4C6E"],["Андроновка",55.741111,37.734444,"МЦК","CC4C6E"],["Нижегородская",55.732222,37.72825,"МЦК","CC4C6E"],["Новохохловская",55.723889,37.716111,"МЦК","CC4C6E"],["Угрешская",55.718333,37.697778,"МЦК","CC4C6E"],["Дубровка",55.71268,37.677775,"МЦК","CC4C6E"],["Автозаводская",55.70631,37.66314,"МЦК","CC4C6E"],["ЗИЛ",55.698333,37.648333,"МЦК","CC4C6E"],["Верхние Котлы",55.69,37.618889,"МЦК","CC4C6E"],["Крымская",55.690038,37.605,"МЦК","CC4C6E"],["Площадь Гагарина",55.706944,37.585833,"МЦК","CC4C6E"],["Лужники",55.720278,37.563056,"МЦК","CC4C6E"],["Кутузовская",55.740833,37.533333,"МЦК","CC4C6E"],["Хорошёво",55.777222,37.507222,"МЦК","CC4C6E"],["Зорге",55.787778,37.504444,"МЦК","CC4C6E"],["Панфиловская",55.799167,37.498889,"МЦК","CC4C6E"],["Стрешнево",55.813611,37.486944,"МЦК","CC4C6E"],["Балтийская",55.825833,37.496111,"МЦК","CC4C6E"],["Коптево",55.839637,37.520037,"МЦК","CC4C6E"],["Лихоборы",55.847222,37.551389,"МЦК","CC4C6E"],["Лобня",56.0048,37.49057,"МЦД-1","F5A528"],["Шереметьевская",55.983882,37.498752,"МЦД-1","F5A528"],["Хлебниково",55.970682,37.504638,"МЦД-1","F5A528"],["Водники",55.953419,37.511143,"МЦД-1","F5A528"],["Долгопрудная",55.938656,37.520542,"МЦД-1","F5A528"],["Новодачная",55.924459,37.527877,"МЦД-1","F5A528"],["Марк",55.904458,37.538242,"МЦД-1","F5A528"],["Лианозово",55.897316,37.553261,"МЦД-1","F5A528"],["Бескудниково",55.882713,37.567768,"МЦД-1","F5A528"],["Дегунино",55.86586,37.573235,"МЦД-1","F5A528"],["Окружная",55.848889,37.571111,"МЦД-1","F5A528"],["Тимирязевская",55.81866,37.574498,"МЦД-1","F5A528"],["Савёловская",55.793936,37.587038,"МЦД-1","F5A528"],["Белорусская",55.775179,37.582303,"МЦД-1","F5A528"],["Беговая",55.773505,37.545518,"МЦД-1","F5A528"],["Москва-Сити",55.754292,37.531551,"МЦД-1","F5A528"],["Фили",55.744263,37.514526,"МЦД-1","F5A528"],["Славянский бульвар",55.729722,37.470556,"МЦД-1","F5A528"],["Кунцевская",55.730554,37.445591,"МЦД-1","F5A528"],["Рабочий Посёлок",55.726957,37.415577,"МЦД-1","F5A528"],["Сетунь",55.723713,37.397259,"МЦД-1","F5A528"],["Немчиновка",55.715668,37.374611,"МЦД-1","F5A528"],["Сколково",55.6668,37.3746,"МЦД-1","F5A528"],["Баковка",55.682816,37.315205,"МЦД-1","F5A528"],["Одинцово",55.67798,37.27773,"МЦД-1","F5A528"],["Нахабино",55.841522,37.185204,"МЦД-2","E74683"],["Аникеевка",55.832099,37.219829,"МЦД-2","E74683"],["Опалиха",55.82333,37.246843,"МЦД-2","E74683"],["Красногорская",55.814571,37.303337,"МЦД-2","E74683"],["Павшино",55.815231,37.341461,"МЦД-2","E74683"],["Пенягино",55.822539,37.361049,"МЦД-2","E74683"],["Волоколамская",55.835154,37.382453,"МЦД-2","E74683"],["Трикотажная",55.833137,37.398967,"МЦД-2","E74683"],["Тушинская",55.825479,37.437024,"МЦД-2","E74683"],["Покровское-Стрешнево",55.814247,37.47678,"МЦД-2","E74683"],["Стрешнево",55.813611,37.486944,"МЦД-2","E74683"],["Красный Балтиец",55.815514,37.526367,"МЦД-2","E74683"],["Гражданская",55.805527,37.55315,"МЦД-2","E74683"],["Дмитровская",55.808056,37.581734,"МЦД-2","E74683"],["Рижская",55.792494,37.636114,"МЦД-2","E74683"],["Площадь трёх вокзалов",55.776087,37.651861,"МЦД-2","E74683"],["Курская",55.757622,37.660767,"МЦД-2","E74683"],["Москва Товарная",55.745358,37.688839,"МЦД-2","E74683"],["Калитники",55.733981,37.702203,"МЦД-2","E74683"],["Новохохловская",55.718523,37.719236,"МЦД-2","E74683"],["Текстильщики",55.708934,37.731283,"МЦД-2","E74683"],["Люблино",55.685112,37.733715,"МЦД-2","E74683"],["Депо",55.674257,37.728446,"МЦД-2","E74683"],["Перерва",55.660809,37.716278,"МЦД-2","E74683"],["Курьяново",55.649722,37.701667,"МЦД-2","E74683"],["Москворечье",55.641239,37.689789,"МЦД-2","E74683"],["Царицыно",55.618309,37.668846,"МЦД-2","E74683"],["Покровское",55.603,37.632,"МЦД-2","E74683"],["Красный строитель",55.589455,37.615093,"МЦД-2","E74683"],["Битца",55.571186,37.611443,"МЦД-2","E74683"],["Бутово",55.548279,37.555668,"МЦД-2","E74683"],["Щербинка",55.509724,37.562008,"МЦД-2","E74683"],["Остафьево",55.50337,37.520055,"МЦД-2","E74683"],["Силикатная",55.470278,37.555278,"МЦД-2","E74683"],["Подольск",55.431667,37.565,"МЦД-2","E74683"],["Марьина Роща",55.800833,37.618889,"МЦД-2","E74683"],["Зеленоград-Крюково",55.979722,37.173611,"МЦД-3","EA5B04"],["Малино",55.969167,37.211667,"МЦД-3","EA5B04"],["Фирсановская",55.960278,37.251111,"МЦД-3","EA5B04"],["Сходня",55.949722,37.298611,"МЦД-3","EA5B04"],["Подрезково",55.941667,37.334722,"МЦД-3","EA5B04"],["Новоподрезково",55.936389,37.351667,"МЦД-3","EA5B04"],["Молжаниново",55.924167,37.380833,"МЦД-3","EA5B04"],["Химки",55.894444,37.450833,"МЦД-3","EA5B04"],["Левобережная",55.886944,37.468611,"МЦД-3","EA5B04"],["Ховрино",55.879444,37.486667,"МЦД-3","EA5B04"],["Грачёвская",55.869444,37.509167,"МЦД-3","EA5B04"],["Моссельмаш",55.862222,37.526389,"МЦД-3","EA5B04"],["Лихоборы",55.85,37.5525,"МЦД-3","EA5B04"],["Петровско-Разумовская",55.839722,37.568333,"МЦД-3","EA5B04"],["Останкино",55.817222,37.603611,"МЦД-3","EA5B04"],["Рижская",55.796944,37.639167,"МЦД-3","EA5B04"],["Митьково",55.786389,37.6675,"МЦД-3","EA5B04"],["Электрозаводская",55.781111,37.705278,"МЦД-3","EA5B04"],["Сортировочная",55.763611,37.720833,"МЦД-3","EA5B04"],["Авиамоторная",55.750278,37.721944,"МЦД-3","EA5B04"],["Андроновка",55.744444,37.741111,"МЦД-3","EA5B04"],["Перово",55.735556,37.765,"МЦД-3","EA5B04"],["Плющево",55.730556,37.774167,"МЦД-3","EA5B04"],["Вешняки",55.721944,37.799167,"МЦД-3","EA5B04"],["Выхино",55.716575,37.815911,"МЦД-3","EA5B04"],["Косино",55.714167,37.8475,"МЦД-3","EA5B04"],["Ухтомская",55.698611,37.864167,"МЦД-3","EA5B04"],["Люберцы I",55.681667,37.896944,"МЦД-3","EA5B04"],["Панки",55.668889,37.9225,"МЦД-3","EA5B04"],["Томилино",55.655,37.954722,"МЦД-3","EA5B04"],["Красково",55.649722,37.9825,"МЦД-3","EA5B04"],["Малаховка",55.645,38.008333,"МЦД-3","EA5B04"],["Удельная",55.634444,38.043889,"МЦД-3","EA5B04"],["Быково",55.626667,38.070556,"МЦД-3","EA5B04"],["Ильинская",55.616389,38.100278,"МЦД-3","EA5B04"],["Отдых",55.601111,38.136944,"МЦД-3","EA5B04"],["Кратово",55.591667,38.16,"МЦД-3","EA5B04"],["Есенинская",55.581944,38.184167,"МЦД-3","EA5B04"],["Фабричная",55.57285,38.2066,"МЦД-3","EA5B04"],["Раменское",55.56546,38.22543,"МЦД-3","EA5B04"],["Ипподром",55.560278,38.238889,"МЦД-3","EA5B04"],["Железнодорожная",55.7525,38.008889,"МЦД-4","00CC66"],["Ольгино",55.751667,37.978611,"МЦД-4","00CC66"],["Кучино",55.752222,37.954722,"МЦД-4","00CC66"],["Салтыковская",55.757778,37.923056,"МЦД-4","00CC66"],["Никольское",55.759722,37.897778,"МЦД-4","00CC66"],["Реутов",55.751389,37.855833,"МЦД-4","00CC66"],["Новогиреево",55.744444,37.818333,"МЦД-4","00CC66"],["Кусково",55.739722,37.795278,"МЦД-4","00CC66"],["Чухлинка",55.7337,37.7644,"МЦД-4","00CC66"],["Нижегородская",55.733333,37.729444,"МЦД-4","00CC66"],["Серп и Молот",55.748056,37.681944,"МЦД-4","00CC66"],["Курская",55.740833,37.660556,"МЦД-4","00CC66"],["Площадь трёх вокзалов",55.776667,37.651111,"МЦД-4","00CC66"],["Рижская",55.793889,37.638611,"МЦД-4","00CC66"],["Марьина Роща",55.800833,37.618889,"МЦД-4","00CC66"],["Савёловская",55.794444,37.590278,"МЦД-4","00CC66"],["Белорусская",55.776389,37.580278,"МЦД-4","00CC66"],["Ермакова Роща",55.765556,37.535278,"МЦД-4","00CC66"],["Москва-Сити",55.750833,37.530278,"МЦД-4","00CC66"],["Кутузовская",55.741944,37.533056,"МЦД-4","00CC66"],["Поклонная",55.728333,37.511667,"МЦД-4","00CC66"],["Минская",55.723333,37.533056,"МЦД-4","00CC66"],["Матвеевское",55.704722,37.482222,"МЦД-4","00CC66"],["Аминьевская",55.699444,37.468056,"МЦД-4","00CC66"],["Очаково I",55.683611,37.451389,"МЦД-4","00CC66"],["Мещерская",55.666667,37.424444,"МЦД-4","00CC66"],["Солнечная",55.656944,37.383611,"МЦД-4","00CC66"],["Новопеределкино",55.639167,37.381111,"МЦД-4","00CC66"],["Переделкино",55.656111,37.353889,"МЦД-4","00CC66"],["Мичуринец",55.646111,37.315,"МЦД-4","00CC66"],["Внуково",55.648889,37.269722,"МЦД-4","00CC66"],["Лесной Городок",55.630278,37.219167,"МЦД-4","00CC66"],["Толстопальцево",55.607778,37.186389,"МЦД-4","00CC66"],["Кокошкино",55.599722,37.171389,"МЦД-4","00CC66"],["Санино",55.583889,37.138333,"МЦД-4","00CC66"],["Крёкшино",55.577778,37.109722,"МЦД-4","00CC66"],["Победа",55.566111,37.093056,"МЦД-4","00CC66"],["Апрелевка",55.550278,37.0675,"МЦД-4","00CC66"]];
    stationDirectory=new Set(data.map(s=>stopId(s[0],s[3])));
    const existing=new Set(data.map(s=>s[0]+'|'+s[3]));
    metroStations=data.concat(rail.filter(s=>!existing.has(s[0]+'|'+s[3]))).sort((a,b)=>a[0].localeCompare(b[0],'ru'));
  }).catch(()=>{});
  await refresh();
  if (accountWorkspace && ['chats','chat'].includes(page()[0])) {
    render();
    await metroReady;
    restoreArea();
    if (['profile','edit-profile','search'].includes(page()[0])) render();
  } else {
    await metroReady;
    restoreArea();
    render();
  }
  const auth = new URLSearchParams(location.search).get('auth');
  if (auth) {
    const url=new URL(location.href);
    url.searchParams.delete('auth');
    history.replaceState(null,'',url);
    const authMessages = {
      linked: 'Способ входа добавлен.',
      already_used: 'Эта почта уже привязана к аккаунту. Войдите по коду на эту почту или через сервис, который использовали при регистрации.',
      email_unverified: 'Подтвердите почту в сервисе входа или войдите по коду на почту.',
      oauth_failed: 'Не удалось завершить вход через внешний сервис. Начните вход заново.',
      unavailable: 'Вход временно недоступен. Попробуйте ещё раз.',
      expired: 'Время входа истекло. Начните вход заново.',
      limit: 'Достигнут лимит. Обратитесь в поддержку.',
      signed_in: '',
      welcome: '',
    };
    notice.textContent = (Object.hasOwn(authMessages, auth) ? authMessages[auth] : null) ?? 'Сначала войдите в аккаунт.';
  }
});

window.setInterval(()=>{
  if (coachApp && state?.user && !document.hidden) void api('presence',{}).catch(()=>{});
  void refreshNotifications();
},26000);

;/* jsQR
                                 Apache License
                           Version 2.0, January 2004
                        http://www.apache.org/licenses/

   TERMS AND CONDITIONS FOR USE, REPRODUCTION, AND DISTRIBUTION

   1. Definitions.

      "License" shall mean the terms and conditions for use, reproduction,
      and distribution as defined by Sections 1 through 9 of this document.

      "Licensor" shall mean the copyright owner or entity authorized by
      the copyright owner that is granting the License.

      "Legal Entity" shall mean the union of the acting entity and all
      other entities that control, are controlled by, or are under common
      control with that entity. For the purposes of this definition,
      "control" means (i) the power, direct or indirect, to cause the
      direction or management of such entity, whether by contract or
      otherwise, or (ii) ownership of fifty percent (50%) or more of the
      outstanding shares, or (iii) beneficial ownership of such entity.

      "You" (or "Your") shall mean an individual or Legal Entity
      exercising permissions granted by this License.

      "Source" form shall mean the preferred form for making modifications,
      including but not limited to software source code, documentation
      source, and configuration files.

      "Object" form shall mean any form resulting from mechanical
      transformation or translation of a Source form, including but
      not limited to compiled object code, generated documentation,
      and conversions to other media types.

      "Work" shall mean the work of authorship, whether in Source or
      Object form, made available under the License, as indicated by a
      copyright notice that is included in or attached to the work
      (an example is provided in the Appendix below).

      "Derivative Works" shall mean any work, whether in Source or Object
      form, that is based on (or derived from) the Work and for which the
      editorial revisions, annotations, elaborations, or other modifications
      represent, as a whole, an original work of authorship. For the purposes
      of this License, Derivative Works shall not include works that remain
      separable from, or merely link (or bind by name) to the interfaces of,
      the Work and Derivative Works thereof.

      "Contribution" shall mean any work of authorship, including
      the original version of the Work and any modifications or additions
      to that Work or Derivative Works thereof, that is intentionally
      submitted to Licensor for inclusion in the Work by the copyright owner
      or by an individual or Legal Entity authorized to submit on behalf of
      the copyright owner. For the purposes of this definition, "submitted"
      means any form of electronic, verbal, or written communication sent
      to the Licensor or its representatives, including but not limited to
      communication on electronic mailing lists, source code control systems,
      and issue tracking systems that are managed by, or on behalf of, the
      Licensor for the purpose of discussing and improving the Work, but
      excluding communication that is conspicuously marked or otherwise
      designated in writing by the copyright owner as "Not a Contribution."

      "Contributor" shall mean Licensor and any individual or Legal Entity
      on behalf of whom a Contribution has been received by Licensor and
      subsequently incorporated within the Work.

   2. Grant of Copyright License. Subject to the terms and conditions of
      this License, each Contributor hereby grants to You a perpetual,
      worldwide, non-exclusive, no-charge, royalty-free, irrevocable
      copyright license to reproduce, prepare Derivative Works of,
      publicly display, publicly perform, sublicense, and distribute the
      Work and such Derivative Works in Source or Object form.

   3. Grant of Patent License. Subject to the terms and conditions of
      this License, each Contributor hereby grants to You a perpetual,
      worldwide, non-exclusive, no-charge, royalty-free, irrevocable
      (except as stated in this section) patent license to make, have made,
      use, offer to sell, sell, import, and otherwise transfer the Work,
      where such license applies only to those patent claims licensable
      by such Contributor that are necessarily infringed by their
      Contribution(s) alone or by combination of their Contribution(s)
      with the Work to which such Contribution(s) was submitted. If You
      institute patent litigation against any entity (including a
      cross-claim or counterclaim in a lawsuit) alleging that the Work
      or a Contribution incorporated within the Work constitutes direct
      or contributory patent infringement, then any patent licenses
      granted to You under this License for that Work shall terminate
      as of the date such litigation is filed.

   4. Redistribution. You may reproduce and distribute copies of the
      Work or Derivative Works thereof in any medium, with or without
      modifications, and in Source or Object form, provided that You
      meet the following conditions:

      (a) You must give any other recipients of the Work or
          Derivative Works a copy of this License; and

      (b) You must cause any modified files to carry prominent notices
          stating that You changed the files; and

      (c) You must retain, in the Source form of any Derivative Works
          that You distribute, all copyright, patent, trademark, and
          attribution notices from the Source form of the Work,
          excluding those notices that do not pertain to any part of
          the Derivative Works; and

      (d) If the Work includes a "NOTICE" text file as part of its
          distribution, then any Derivative Works that You distribute must
          include a readable copy of the attribution notices contained
          within such NOTICE file, excluding those notices that do not
          pertain to any part of the Derivative Works, in at least one
          of the following places: within a NOTICE text file distributed
          as part of the Derivative Works; within the Source form or
          documentation, if provided along with the Derivative Works; or,
          within a display generated by the Derivative Works, if and
          wherever such third-party notices normally appear. The contents
          of the NOTICE file are for informational purposes only and
          do not modify the License. You may add Your own attribution
          notices within Derivative Works that You distribute, alongside
          or as an addendum to the NOTICE text from the Work, provided
          that such additional attribution notices cannot be construed
          as modifying the License.

      You may add Your own copyright statement to Your modifications and
      may provide additional or different license terms and conditions
      for use, reproduction, or distribution of Your modifications, or
      for any such Derivative Works as a whole, provided Your use,
      reproduction, and distribution of the Work otherwise complies with
      the conditions stated in this License.

   5. Submission of Contributions. Unless You explicitly state otherwise,
      any Contribution intentionally submitted for inclusion in the Work
      by You to the Licensor shall be under the terms and conditions of
      this License, without any additional terms or conditions.
      Notwithstanding the above, nothing herein shall supersede or modify
      the terms of any separate license agreement you may have executed
      with Licensor regarding such Contributions.

   6. Trademarks. This License does not grant permission to use the trade
      names, trademarks, service marks, or product names of the Licensor,
      except as required for reasonable and customary use in describing the
      origin of the Work and reproducing the content of the NOTICE file.

   7. Disclaimer of Warranty. Unless required by applicable law or
      agreed to in writing, Licensor provides the Work (and each
      Contributor provides its Contributions) on an "AS IS" BASIS,
      WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or
      implied, including, without limitation, any warranties or conditions
      of TITLE, NON-INFRINGEMENT, MERCHANTABILITY, or FITNESS FOR A
      PARTICULAR PURPOSE. You are solely responsible for determining the
      appropriateness of using or redistributing the Work and assume any
      risks associated with Your exercise of permissions under this License.

   8. Limitation of Liability. In no event and under no legal theory,
      whether in tort (including negligence), contract, or otherwise,
      unless required by applicable law (such as deliberate and grossly
      negligent acts) or agreed to in writing, shall any Contributor be
      liable to You for damages, including any direct, indirect, special,
      incidental, or consequential damages of any character arising as a
      result of this License or out of the use or inability to use the
      Work (including but not limited to damages for loss of goodwill,
      work stoppage, computer failure or malfunction, or any and all
      other commercial damages or losses), even if such Contributor
      has been advised of the possibility of such damages.

   9. Accepting Warranty or Additional Liability. While redistributing
      the Work or Derivative Works thereof, You may choose to offer,
      and charge a fee for, acceptance of support, warranty, indemnity,
      or other liability obligations and/or rights consistent with this
      License. However, in accepting such obligations, You may act only
      on Your own behalf and on Your sole responsibility, not on behalf
      of any other Contributor, and only if You agree to indemnify,
      defend, and hold each Contributor harmless for any liability
      incurred by, or claims asserted against, such Contributor by reason
      of your accepting any such warranty or additional liability.

   END OF TERMS AND CONDITIONS

   APPENDIX: How to apply the Apache License to your work.

      To apply the Apache License to your work, attach the following
      boilerplate notice, with the fields enclosed by brackets "{}"
      replaced with your own identifying information. (Don't include
      the brackets!)  The text should be enclosed in the appropriate
      comment syntax for the file format. We also recommend that a
      file or class name and description of purpose be included on the
      same "printed page" as the copyright notice for easier
      identification within third-party archives.

   Copyright {yyyy} {name of copyright owner}

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

       http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License.

*/
!function(o,e){"object"==typeof exports&&"object"==typeof module?module.exports=e():"function"==typeof define&&define.amd?define([],e):"object"==typeof exports?exports.jsQR=e():o.jsQR=e()}("undefined"!=typeof self?self:this,function(){return function(o){var e={};function r(t){if(e[t])return e[t].exports;var c=e[t]={i:t,l:!1,exports:{}};return o[t].call(c.exports,c,c.exports,r),c.l=!0,c.exports}return r.m=o,r.c=e,r.d=function(o,e,t){r.o(o,e)||Object.defineProperty(o,e,{configurable:!1,enumerable:!0,get:t})},r.n=function(o){var e=o&&o.__esModule?function(){return o.default}:function(){return o};return r.d(e,"a",e),e},r.o=function(o,e){return Object.prototype.hasOwnProperty.call(o,e)},r.p="",r(r.s=3)}([function(o,e,r){"use strict";Object.defineProperty(e,"__esModule",{value:!0});var t=function(){function o(o,e){this.width=e,this.height=o.length/e,this.data=o}return o.createEmpty=function(e,r){return new o(new Uint8ClampedArray(e*r),e)},o.prototype.get=function(o,e){return!(o<0||o>=this.width||e<0||e>=this.height)&&!!this.data[e*this.width+o]},o.prototype.set=function(o,e,r){this.data[e*this.width+o]=r?1:0},o.prototype.setRegion=function(o,e,r,t,c){for(var s=e;s<e+t;s++)for(var a=o;a<o+r;a++)this.set(a,s,!!c)},o}();e.BitMatrix=t},function(o,e,r){"use strict";Object.defineProperty(e,"__esModule",{value:!0});var t=r(2);e.addOrSubtractGF=function(o,e){return o^e};var c=function(){function o(o,e,r){this.primitive=o,this.size=e,this.generatorBase=r,this.expTable=new Array(this.size),this.logTable=new Array(this.size);for(var c=1,s=0;s<this.size;s++)this.expTable[s]=c,(c*=2)>=this.size&&(c=(c^this.primitive)&this.size-1);for(s=0;s<this.size-1;s++)this.logTable[this.expTable[s]]=s;this.zero=new t.default(this,Uint8ClampedArray.from([0])),this.one=new t.default(this,Uint8ClampedArray.from([1]))}return o.prototype.multiply=function(o,e){return 0===o||0===e?0:this.expTable[(this.logTable[o]+this.logTable[e])%(this.size-1)]},o.prototype.inverse=function(o){if(0===o)throw new Error("Can't invert 0");return this.expTable[this.size-this.logTable[o]-1]},o.prototype.buildMonomial=function(o,e){if(o<0)throw new Error("Invalid monomial degree less than 0");if(0===e)return this.zero;var r=new Uint8ClampedArray(o+1);return r[0]=e,new t.default(this,r)},o.prototype.log=function(o){if(0===o)throw new Error("Can't take log(0)");return this.logTable[o]},o.prototype.exp=function(o){return this.expTable[o]},o}();e.default=c},function(o,e,r){"use strict";Object.defineProperty(e,"__esModule",{value:!0});var t=r(1),c=function(){function o(o,e){if(0===e.length)throw new Error("No coefficients.");this.field=o;var r=e.length;if(r>1&&0===e[0]){for(var t=1;t<r&&0===e[t];)t++;if(t===r)this.coefficients=o.zero.coefficients;else{this.coefficients=new Uint8ClampedArray(r-t);for(var c=0;c<this.coefficients.length;c++)this.coefficients[c]=e[t+c]}}else this.coefficients=e}return o.prototype.degree=function(){return this.coefficients.length-1},o.prototype.isZero=function(){return 0===this.coefficients[0]},o.prototype.getCoefficient=function(o){return this.coefficients[this.coefficients.length-1-o]},o.prototype.addOrSubtract=function(e){var r;if(this.isZero())return e;if(e.isZero())return this;var c=this.coefficients,s=e.coefficients;c.length>s.length&&(c=(r=[s,c])[0],s=r[1]);for(var a=new Uint8ClampedArray(s.length),n=s.length-c.length,d=0;d<n;d++)a[d]=s[d];for(d=n;d<s.length;d++)a[d]=t.addOrSubtractGF(c[d-n],s[d]);return new o(this.field,a)},o.prototype.multiply=function(e){if(0===e)return this.field.zero;if(1===e)return this;for(var r=this.coefficients.length,t=new Uint8ClampedArray(r),c=0;c<r;c++)t[c]=this.field.multiply(this.coefficients[c],e);return new o(this.field,t)},o.prototype.multiplyPoly=function(e){if(this.isZero()||e.isZero())return this.field.zero;for(var r=this.coefficients,c=r.length,s=e.coefficients,a=s.length,n=new Uint8ClampedArray(c+a-1),d=0;d<c;d++)for(var l=r[d],i=0;i<a;i++)n[d+i]=t.addOrSubtractGF(n[d+i],this.field.multiply(l,s[i]));return new o(this.field,n)},o.prototype.multiplyByMonomial=function(e,r){if(e<0)throw new Error("Invalid degree less than 0");if(0===r)return this.field.zero;for(var t=this.coefficients.length,c=new Uint8ClampedArray(t+e),s=0;s<t;s++)c[s]=this.field.multiply(this.coefficients[s],r);return new o(this.field,c)},o.prototype.evaluateAt=function(o){var e=0;if(0===o)return this.getCoefficient(0);var r=this.coefficients.length;if(1===o)return this.coefficients.forEach(function(o){e=t.addOrSubtractGF(e,o)}),e;e=this.coefficients[0];for(var c=1;c<r;c++)e=t.addOrSubtractGF(this.field.multiply(o,e),this.coefficients[c]);return e},o}();e.default=c},function(o,e,r){"use strict";Object.defineProperty(e,"__esModule",{value:!0});var t=r(4),c=r(5),s=r(11),a=r(12);function n(o){var e=a.locate(o);if(!e)return null;for(var r=0,t=e;r<t.length;r++){var n=t[r],d=s.extract(o,n),l=c.decode(d.matrix);if(l)return{binaryData:l.bytes,data:l.text,chunks:l.chunks,version:l.version,location:{topRightCorner:d.mappingFunction(n.dimension,0),topLeftCorner:d.mappingFunction(0,0),bottomRightCorner:d.mappingFunction(n.dimension,n.dimension),bottomLeftCorner:d.mappingFunction(0,n.dimension),topRightFinderPattern:n.topRight,topLeftFinderPattern:n.topLeft,bottomLeftFinderPattern:n.bottomLeft,bottomRightAlignmentPattern:n.alignmentPattern}}}return null}var d={inversionAttempts:"attemptBoth"};function l(o,e,r,c){void 0===c&&(c={});var s=d;Object.keys(s||{}).forEach(function(o){s[o]=c[o]||s[o]});var a="attemptBoth"===s.inversionAttempts||"invertFirst"===s.inversionAttempts,l="onlyInvert"===s.inversionAttempts||"invertFirst"===s.inversionAttempts,i=t.binarize(o,e,r,a),B=i.binarized,k=i.inverted,u=n(l?k:B);return u||"attemptBoth"!==s.inversionAttempts&&"invertFirst"!==s.inversionAttempts||(u=n(l?B:k)),u}l.default=l,e.default=l},function(o,e,r){"use strict";Object.defineProperty(e,"__esModule",{value:!0});var t=r(0);function c(o,e,r){return o<e?e:o>r?r:o}var s=function(){function o(o,e){this.width=o,this.data=new Uint8ClampedArray(o*e)}return o.prototype.get=function(o,e){return this.data[e*this.width+o]},o.prototype.set=function(o,e,r){this.data[e*this.width+o]=r},o}();e.binarize=function(o,e,r,a){if(o.length!==e*r*4)throw new Error("Malformed data passed to binarizer.");for(var n=new s(e,r),d=0;d<e;d++)for(var l=0;l<r;l++){var i=o[4*(l*e+d)+0],B=o[4*(l*e+d)+1],k=o[4*(l*e+d)+2];n.set(d,l,.2126*i+.7152*B+.0722*k)}for(var u=Math.ceil(e/8),C=Math.ceil(r/8),m=new s(u,C),f=0;f<C;f++)for(var w=0;w<u;w++){var P=0,v=1/0,h=0;for(l=0;l<8;l++)for(d=0;d<8;d++){var y=n.get(8*w+d,8*f+l);P+=y,v=Math.min(v,y),h=Math.max(h,y)}var p=P/Math.pow(8,2);if(h-v<=24&&(p=v/2,f>0&&w>0)){var b=(m.get(w,f-1)+2*m.get(w-1,f)+m.get(w-1,f-1))/4;v<b&&(p=b)}m.set(w,f,p)}var g=t.BitMatrix.createEmpty(e,r),x=null;for(a&&(x=t.BitMatrix.createEmpty(e,r)),f=0;f<C;f++)for(w=0;w<u;w++){for(var M=c(w,2,u-3),L=c(f,2,C-3),N=(P=0,-2);N<=2;N++)for(var I=-2;I<=2;I++)P+=m.get(M+N,L+I);var O=P/25;for(N=0;N<8;N++)for(I=0;I<8;I++){d=8*w+N,l=8*f+I;var z=n.get(d,l);g.set(d,l,z<=O),a&&x.set(d,l,!(z<=O))}}return a?{binarized:g,inverted:x}:{binarized:g}}},function(o,e,r){"use strict";Object.defineProperty(e,"__esModule",{value:!0});var t=r(0),c=r(6),s=r(9),a=r(10);function n(o,e){for(var r=o^e,t=0;r;)t++,r&=r-1;return t}function d(o,e){return e<<1|o}var l=[{bits:21522,formatInfo:{errorCorrectionLevel:1,dataMask:0}},{bits:20773,formatInfo:{errorCorrectionLevel:1,dataMask:1}},{bits:24188,formatInfo:{errorCorrectionLevel:1,dataMask:2}},{bits:23371,formatInfo:{errorCorrectionLevel:1,dataMask:3}},{bits:17913,formatInfo:{errorCorrectionLevel:1,dataMask:4}},{bits:16590,formatInfo:{errorCorrectionLevel:1,dataMask:5}},{bits:20375,formatInfo:{errorCorrectionLevel:1,dataMask:6}},{bits:19104,formatInfo:{errorCorrectionLevel:1,dataMask:7}},{bits:30660,formatInfo:{errorCorrectionLevel:0,dataMask:0}},{bits:29427,formatInfo:{errorCorrectionLevel:0,dataMask:1}},{bits:32170,formatInfo:{errorCorrectionLevel:0,dataMask:2}},{bits:30877,formatInfo:{errorCorrectionLevel:0,dataMask:3}},{bits:26159,formatInfo:{errorCorrectionLevel:0,dataMask:4}},{bits:25368,formatInfo:{errorCorrectionLevel:0,dataMask:5}},{bits:27713,formatInfo:{errorCorrectionLevel:0,dataMask:6}},{bits:26998,formatInfo:{errorCorrectionLevel:0,dataMask:7}},{bits:5769,formatInfo:{errorCorrectionLevel:3,dataMask:0}},{bits:5054,formatInfo:{errorCorrectionLevel:3,dataMask:1}},{bits:7399,formatInfo:{errorCorrectionLevel:3,dataMask:2}},{bits:6608,formatInfo:{errorCorrectionLevel:3,dataMask:3}},{bits:1890,formatInfo:{errorCorrectionLevel:3,dataMask:4}},{bits:597,formatInfo:{errorCorrectionLevel:3,dataMask:5}},{bits:3340,formatInfo:{errorCorrectionLevel:3,dataMask:6}},{bits:2107,formatInfo:{errorCorrectionLevel:3,dataMask:7}},{bits:13663,formatInfo:{errorCorrectionLevel:2,dataMask:0}},{bits:12392,formatInfo:{errorCorrectionLevel:2,dataMask:1}},{bits:16177,formatInfo:{errorCorrectionLevel:2,dataMask:2}},{bits:14854,formatInfo:{errorCorrectionLevel:2,dataMask:3}},{bits:9396,formatInfo:{errorCorrectionLevel:2,dataMask:4}},{bits:8579,formatInfo:{errorCorrectionLevel:2,dataMask:5}},{bits:11994,formatInfo:{errorCorrectionLevel:2,dataMask:6}},{bits:11245,formatInfo:{errorCorrectionLevel:2,dataMask:7}}],i=[function(o){return(o.y+o.x)%2==0},function(o){return o.y%2==0},function(o){return o.x%3==0},function(o){return(o.y+o.x)%3==0},function(o){return(Math.floor(o.y/2)+Math.floor(o.x/3))%2==0},function(o){return o.x*o.y%2+o.x*o.y%3==0},function(o){return(o.y*o.x%2+o.y*o.x%3)%2==0},function(o){return((o.y+o.x)%2+o.y*o.x%3)%2==0}];function B(o,e,r){for(var c=i[r.dataMask],s=o.height,a=function(o){var e=17+4*o.versionNumber,r=t.BitMatrix.createEmpty(e,e);r.setRegion(0,0,9,9,!0),r.setRegion(e-8,0,8,9,!0),r.setRegion(0,e-8,9,8,!0);for(var c=0,s=o.alignmentPatternCenters;c<s.length;c++)for(var a=s[c],n=0,d=o.alignmentPatternCenters;n<d.length;n++){var l=d[n];6===a&&6===l||6===a&&l===e-7||a===e-7&&6===l||r.setRegion(a-2,l-2,5,5,!0)}return r.setRegion(6,9,1,e-17,!0),r.setRegion(9,6,e-17,1,!0),o.versionNumber>6&&(r.setRegion(e-11,0,3,6,!0),r.setRegion(0,e-11,6,3,!0)),r}(e),n=[],l=0,B=0,k=!0,u=s-1;u>0;u-=2){6===u&&u--;for(var C=0;C<s;C++)for(var m=k?s-1-C:C,f=0;f<2;f++){var w=u-f;if(!a.get(w,m)){B++;var P=o.get(w,m);c({y:m,x:w})&&(P=!P),l=d(P,l),8===B&&(n.push(l),B=0,l=0)}}k=!k}return n}function k(o){var e=function(o){var e=o.height,r=Math.floor((e-17)/4);if(r<=6)return a.VERSIONS[r-1];for(var t=0,c=5;c>=0;c--)for(var s=e-9;s>=e-11;s--)t=d(o.get(s,c),t);var l=0;for(s=5;s>=0;s--)for(c=e-9;c>=e-11;c--)l=d(o.get(s,c),l);for(var i,B=1/0,k=0,u=a.VERSIONS;k<u.length;k++){var C=u[k];if(C.infoBits===t||C.infoBits===l)return C;var m=n(t,C.infoBits);m<B&&(i=C,B=m),(m=n(l,C.infoBits))<B&&(i=C,B=m)}return B<=3?i:void 0}(o);if(!e)return null;var r=function(o){for(var e=0,r=0;r<=8;r++)6!==r&&(e=d(o.get(r,8),e));for(var t=7;t>=0;t--)6!==t&&(e=d(o.get(8,t),e));var c=o.height,s=0;for(t=c-1;t>=c-7;t--)s=d(o.get(8,t),s);for(r=c-8;r<c;r++)s=d(o.get(r,8),s);for(var a=1/0,i=null,B=0,k=l;B<k.length;B++){var u=k[B],C=u.bits,m=u.formatInfo;if(C===e||C===s)return m;var f=n(e,C);f<a&&(i=m,a=f),e!==s&&(f=n(s,C))<a&&(i=m,a=f)}return a<=3?i:null}(o);if(!r)return null;var t=function(o,e,r){var t=e.errorCorrectionLevels[r],c=[],s=0;if(t.ecBlocks.forEach(function(o){for(var e=0;e<o.numBlocks;e++)c.push({numDataCodewords:o.dataCodewordsPerBlock,codewords:[]}),s+=o.dataCodewordsPerBlock+t.ecCodewordsPerBlock}),o.length<s)return null;o=o.slice(0,s);for(var a=t.ecBlocks[0].dataCodewordsPerBlock,n=0;n<a;n++)for(var d=0,l=c;d<l.length;d++)l[d].codewords.push(o.shift());if(t.ecBlocks.length>1){var i=t.ecBlocks[0].numBlocks,B=t.ecBlocks[1].numBlocks;for(n=0;n<B;n++)c[i+n].codewords.push(o.shift())}for(;o.length>0;)for(var k=0,u=c;k<u.length;k++)u[k].codewords.push(o.shift());return c}(B(o,e,r),e,r.errorCorrectionLevel);if(!t)return null;for(var i=t.reduce(function(o,e){return o+e.numDataCodewords},0),k=new Uint8ClampedArray(i),u=0,C=0,m=t;C<m.length;C++){var f=m[C],w=s.decode(f.codewords,f.codewords.length-f.numDataCodewords);if(!w)return null;for(var P=0;P<f.numDataCodewords;P++)k[u++]=w[P]}try{return c.decode(k,e.versionNumber)}catch(o){return null}}e.decode=function(o){if(null==o)return null;var e=k(o);if(e)return e;for(var r=0;r<o.width;r++)for(var t=r+1;t<o.height;t++)o.get(r,t)!==o.get(t,r)&&(o.set(r,t,!o.get(r,t)),o.set(t,r,!o.get(t,r)));return k(o)}},function(o,e,r){"use strict";Object.defineProperty(e,"__esModule",{value:!0});var t,c,s=r(7),a=r(8);function n(o,e){for(var r=[],t="",c=[10,12,14][e],s=o.readBits(c);s>=3;){if((l=o.readBits(10))>=1e3)throw new Error("Invalid numeric value above 999");var a=Math.floor(l/100),n=Math.floor(l/10)%10,d=l%10;r.push(48+a,48+n,48+d),t+=a.toString()+n.toString()+d.toString(),s-=3}if(2===s){if((l=o.readBits(7))>=100)throw new Error("Invalid numeric value above 99");a=Math.floor(l/10),n=l%10;r.push(48+a,48+n),t+=a.toString()+n.toString()}else if(1===s){var l;if((l=o.readBits(4))>=10)throw new Error("Invalid numeric value above 9");r.push(48+l),t+=l.toString()}return{bytes:r,text:t}}!function(o){o.Numeric="numeric",o.Alphanumeric="alphanumeric",o.Byte="byte",o.Kanji="kanji",o.ECI="eci"}(t=e.Mode||(e.Mode={})),function(o){o[o.Terminator=0]="Terminator",o[o.Numeric=1]="Numeric",o[o.Alphanumeric=2]="Alphanumeric",o[o.Byte=4]="Byte",o[o.Kanji=8]="Kanji",o[o.ECI=7]="ECI"}(c||(c={}));var d=["0","1","2","3","4","5","6","7","8","9","A","B","C","D","E","F","G","H","I","J","K","L","M","N","O","P","Q","R","S","T","U","V","W","X","Y","Z"," ","$","%","*","+","-",".","/",":"];function l(o,e){for(var r=[],t="",c=[9,11,13][e],s=o.readBits(c);s>=2;){var a=o.readBits(11),n=Math.floor(a/45),l=a%45;r.push(d[n].charCodeAt(0),d[l].charCodeAt(0)),t+=d[n]+d[l],s-=2}if(1===s){n=o.readBits(6);r.push(d[n].charCodeAt(0)),t+=d[n]}return{bytes:r,text:t}}function i(o,e){for(var r=[],t="",c=[8,16,16][e],s=o.readBits(c),a=0;a<s;a++){var n=o.readBits(8);r.push(n)}try{t+=decodeURIComponent(r.map(function(o){return"%"+("0"+o.toString(16)).substr(-2)}).join(""))}catch(o){}return{bytes:r,text:t}}function B(o,e){for(var r=[],t="",c=[8,10,12][e],s=o.readBits(c),n=0;n<s;n++){var d=o.readBits(13),l=Math.floor(d/192)<<8|d%192;l+=l<7936?33088:49472,r.push(l>>8,255&l),t+=String.fromCharCode(a.shiftJISTable[l])}return{bytes:r,text:t}}e.decode=function(o,e){for(var r,a,d,k,u=new s.BitStream(o),C=e<=9?0:e<=26?1:2,m={text:"",bytes:[],chunks:[],version:e};u.available()>=4;){var f=u.readBits(4);if(f===c.Terminator)return m;if(f===c.ECI)0===u.readBits(1)?m.chunks.push({type:t.ECI,assignmentNumber:u.readBits(7)}):0===u.readBits(1)?m.chunks.push({type:t.ECI,assignmentNumber:u.readBits(14)}):0===u.readBits(1)?m.chunks.push({type:t.ECI,assignmentNumber:u.readBits(21)}):m.chunks.push({type:t.ECI,assignmentNumber:-1});else if(f===c.Numeric){var w=n(u,C);m.text+=w.text,(r=m.bytes).push.apply(r,w.bytes),m.chunks.push({type:t.Numeric,text:w.text})}else if(f===c.Alphanumeric){var P=l(u,C);m.text+=P.text,(a=m.bytes).push.apply(a,P.bytes),m.chunks.push({type:t.Alphanumeric,text:P.text})}else if(f===c.Byte){var v=i(u,C);m.text+=v.text,(d=m.bytes).push.apply(d,v.bytes),m.chunks.push({type:t.Byte,bytes:v.bytes,text:v.text})}else if(f===c.Kanji){var h=B(u,C);m.text+=h.text,(k=m.bytes).push.apply(k,h.bytes),m.chunks.push({type:t.Kanji,bytes:h.bytes,text:h.text})}}if(0===u.available()||0===u.readBits(u.available()))return m}},function(o,e,r){"use strict";Object.defineProperty(e,"__esModule",{value:!0});var t=function(){function o(o){this.byteOffset=0,this.bitOffset=0,this.bytes=o}return o.prototype.readBits=function(o){if(o<1||o>32||o>this.available())throw new Error("Cannot read "+o.toString()+" bits");var e=0;if(this.bitOffset>0){var r=8-this.bitOffset,t=o<r?o:r,c=255>>8-t<<(s=r-t);e=(this.bytes[this.byteOffset]&c)>>s,o-=t,this.bitOffset+=t,8===this.bitOffset&&(this.bitOffset=0,this.byteOffset++)}if(o>0){for(;o>=8;)e=e<<8|255&this.bytes[this.byteOffset],this.byteOffset++,o-=8;if(o>0){var s;c=255>>(s=8-o)<<s;e=e<<o|(this.bytes[this.byteOffset]&c)>>s,this.bitOffset+=o}}return e},o.prototype.available=function(){return 8*(this.bytes.length-this.byteOffset)-this.bitOffset},o}();e.BitStream=t},function(o,e,r){"use strict";Object.defineProperty(e,"__esModule",{value:!0}),e.shiftJISTable={32:32,33:33,34:34,35:35,36:36,37:37,38:38,39:39,40:40,41:41,42:42,43:43,44:44,45:45,46:46,47:47,48:48,49:49,50:50,51:51,52:52,53:53,54:54,55:55,56:56,57:57,58:58,59:59,60:60,61:61,62:62,63:63,64:64,65:65,66:66,67:67,68:68,69:69,70:70,71:71,72:72,73:73,74:74,75:75,76:76,77:77,78:78,79:79,80:80,81:81,82:82,83:83,84:84,85:85,86:86,87:87,88:88,89:89,90:90,91:91,92:165,93:93,94:94,95:95,96:96,97:97,98:98,99:99,100:100,101:101,102:102,103:103,104:104,105:105,106:106,107:107,108:108,109:109,110:110,111:111,112:112,113:113,114:114,115:115,116:116,117:117,118:118,119:119,120:120,121:121,122:122,123:123,124:124,125:125,126:8254,33088:12288,33089:12289,33090:12290,33091:65292,33092:65294,33093:12539,33094:65306,33095:65307,33096:65311,33097:65281,33098:12443,33099:12444,33100:180,33101:65344,33102:168,33103:65342,33104:65507,33105:65343,33106:12541,33107:12542,33108:12445,33109:12446,33110:12291,33111:20189,33112:12293,33113:12294,33114:12295,33115:12540,33116:8213,33117:8208,33118:65295,33119:92,33120:12316,33121:8214,33122:65372,33123:8230,33124:8229,33125:8216,33126:8217,33127:8220,33128:8221,33129:65288,33130:65289,33131:12308,33132:12309,33133:65339,33134:65341,33135:65371,33136:65373,33137:12296,33138:12297,33139:12298,33140:12299,33141:12300,33142:12301,33143:12302,33144:12303,33145:12304,33146:12305,33147:65291,33148:8722,33149:177,33150:215,33152:247,33153:65309,33154:8800,33155:65308,33156:65310,33157:8806,33158:8807,33159:8734,33160:8756,33161:9794,33162:9792,33163:176,33164:8242,33165:8243,33166:8451,33167:65509,33168:65284,33169:162,33170:163,33171:65285,33172:65283,33173:65286,33174:65290,33175:65312,33176:167,33177:9734,33178:9733,33179:9675,33180:9679,33181:9678,33182:9671,33183:9670,33184:9633,33185:9632,33186:9651,33187:9650,33188:9661,33189:9660,33190:8251,33191:12306,33192:8594,33193:8592,33194:8593,33195:8595,33196:12307,33208:8712,33209:8715,33210:8838,33211:8839,33212:8834,33213:8835,33214:8746,33215:8745,33224:8743,33225:8744,33226:172,33227:8658,33228:8660,33229:8704,33230:8707,33242:8736,33243:8869,33244:8978,33245:8706,33246:8711,33247:8801,33248:8786,33249:8810,33250:8811,33251:8730,33252:8765,33253:8733,33254:8757,33255:8747,33256:8748,33264:8491,33265:8240,33266:9839,33267:9837,33268:9834,33269:8224,33270:8225,33271:182,33276:9711,33359:65296,33360:65297,33361:65298,33362:65299,33363:65300,33364:65301,33365:65302,33366:65303,33367:65304,33368:65305,33376:65313,33377:65314,33378:65315,33379:65316,33380:65317,33381:65318,33382:65319,33383:65320,33384:65321,33385:65322,33386:65323,33387:65324,33388:65325,33389:65326,33390:65327,33391:65328,33392:65329,33393:65330,33394:65331,33395:65332,33396:65333,33397:65334,33398:65335,33399:65336,33400:65337,33401:65338,33409:65345,33410:65346,33411:65347,33412:65348,33413:65349,33414:65350,33415:65351,33416:65352,33417:65353,33418:65354,33419:65355,33420:65356,33421:65357,33422:65358,33423:65359,33424:65360,33425:65361,33426:65362,33427:65363,33428:65364,33429:65365,33430:65366,33431:65367,33432:65368,33433:65369,33434:65370,33439:12353,33440:12354,33441:12355,33442:12356,33443:12357,33444:12358,33445:12359,33446:12360,33447:12361,33448:12362,33449:12363,33450:12364,33451:12365,33452:12366,33453:12367,33454:12368,33455:12369,33456:12370,33457:12371,33458:12372,33459:12373,33460:12374,33461:12375,33462:12376,33463:12377,33464:12378,33465:12379,33466:12380,33467:12381,33468:12382,33469:12383,33470:12384,33471:12385,33472:12386,33473:12387,33474:12388,33475:12389,33476:12390,33477:12391,33478:12392,33479:12393,33480:12394,33481:12395,33482:12396,33483:12397,33484:12398,33485:12399,33486:12400,33487:12401,33488:12402,33489:12403,33490:12404,33491:12405,33492:12406,33493:12407,33494:12408,33495:12409,33496:12410,33497:12411,33498:12412,33499:12413,33500:12414,33501:12415,33502:12416,33503:12417,33504:12418,33505:12419,33506:12420,33507:12421,33508:12422,33509:12423,33510:12424,33511:12425,33512:12426,33513:12427,33514:12428,33515:12429,33516:12430,33517:12431,33518:12432,33519:12433,33520:12434,33521:12435,33600:12449,33601:12450,33602:12451,33603:12452,33604:12453,33605:12454,33606:12455,33607:12456,33608:12457,33609:12458,33610:12459,33611:12460,33612:12461,33613:12462,33614:12463,33615:12464,33616:12465,33617:12466,33618:12467,33619:12468,33620:12469,33621:12470,33622:12471,33623:12472,33624:12473,33625:12474,33626:12475,33627:12476,33628:12477,33629:12478,33630:12479,33631:12480,33632:12481,33633:12482,33634:12483,33635:12484,33636:12485,33637:12486,33638:12487,33639:12488,33640:12489,33641:12490,33642:12491,33643:12492,33644:12493,33645:12494,33646:12495,33647:12496,33648:12497,33649:12498,33650:12499,33651:12500,33652:12501,33653:12502,33654:12503,33655:12504,33656:12505,33657:12506,33658:12507,33659:12508,33660:12509,33661:12510,33662:12511,33664:12512,33665:12513,33666:12514,33667:12515,33668:12516,33669:12517,33670:12518,33671:12519,33672:12520,33673:12521,33674:12522,33675:12523,33676:12524,33677:12525,33678:12526,33679:12527,33680:12528,33681:12529,33682:12530,33683:12531,33684:12532,33685:12533,33686:12534,33695:913,33696:914,33697:915,33698:916,33699:917,33700:918,33701:919,33702:920,33703:921,33704:922,33705:923,33706:924,33707:925,33708:926,33709:927,33710:928,33711:929,33712:931,33713:932,33714:933,33715:934,33716:935,33717:936,33718:937,33727:945,33728:946,33729:947,33730:948,33731:949,33732:950,33733:951,33734:952,33735:953,33736:954,33737:955,33738:956,33739:957,33740:958,33741:959,33742:960,33743:961,33744:963,33745:964,33746:965,33747:966,33748:967,33749:968,33750:969,33856:1040,33857:1041,33858:1042,33859:1043,33860:1044,33861:1045,33862:1025,33863:1046,33864:1047,33865:1048,33866:1049,33867:1050,33868:1051,33869:1052,33870:1053,33871:1054,33872:1055,33873:1056,33874:1057,33875:1058,33876:1059,33877:1060,33878:1061,33879:1062,33880:1063,33881:1064,33882:1065,33883:1066,33884:1067,33885:1068,33886:1069,33887:1070,33888:1071,33904:1072,33905:1073,33906:1074,33907:1075,33908:1076,33909:1077,33910:1105,33911:1078,33912:1079,33913:1080,33914:1081,33915:1082,33916:1083,33917:1084,33918:1085,33920:1086,33921:1087,33922:1088,33923:1089,33924:1090,33925:1091,33926:1092,33927:1093,33928:1094,33929:1095,33930:1096,33931:1097,33932:1098,33933:1099,33934:1100,33935:1101,33936:1102,33937:1103,33951:9472,33952:9474,33953:9484,33954:9488,33955:9496,33956:9492,33957:9500,33958:9516,33959:9508,33960:9524,33961:9532,33962:9473,33963:9475,33964:9487,33965:9491,33966:9499,33967:9495,33968:9507,33969:9523,33970:9515,33971:9531,33972:9547,33973:9504,33974:9519,33975:9512,33976:9527,33977:9535,33978:9501,33979:9520,33980:9509,33981:9528,33982:9538,34975:20124,34976:21782,34977:23043,34978:38463,34979:21696,34980:24859,34981:25384,34982:23030,34983:36898,34984:33909,34985:33564,34986:31312,34987:24746,34988:25569,34989:28197,34990:26093,34991:33894,34992:33446,34993:39925,34994:26771,34995:22311,34996:26017,34997:25201,34998:23451,34999:22992,35e3:34427,35001:39156,35002:32098,35003:32190,35004:39822,35005:25110,35006:31903,35007:34999,35008:23433,35009:24245,35010:25353,35011:26263,35012:26696,35013:38343,35014:38797,35015:26447,35016:20197,35017:20234,35018:20301,35019:20381,35020:20553,35021:22258,35022:22839,35023:22996,35024:23041,35025:23561,35026:24799,35027:24847,35028:24944,35029:26131,35030:26885,35031:28858,35032:30031,35033:30064,35034:31227,35035:32173,35036:32239,35037:32963,35038:33806,35039:34915,35040:35586,35041:36949,35042:36986,35043:21307,35044:20117,35045:20133,35046:22495,35047:32946,35048:37057,35049:30959,35050:19968,35051:22769,35052:28322,35053:36920,35054:31282,35055:33576,35056:33419,35057:39983,35058:20801,35059:21360,35060:21693,35061:21729,35062:22240,35063:23035,35064:24341,35065:39154,35066:28139,35067:32996,35068:34093,35136:38498,35137:38512,35138:38560,35139:38907,35140:21515,35141:21491,35142:23431,35143:28879,35144:32701,35145:36802,35146:38632,35147:21359,35148:40284,35149:31418,35150:19985,35151:30867,35152:33276,35153:28198,35154:22040,35155:21764,35156:27421,35157:34074,35158:39995,35159:23013,35160:21417,35161:28006,35162:29916,35163:38287,35164:22082,35165:20113,35166:36939,35167:38642,35168:33615,35169:39180,35170:21473,35171:21942,35172:23344,35173:24433,35174:26144,35175:26355,35176:26628,35177:27704,35178:27891,35179:27945,35180:29787,35181:30408,35182:31310,35183:38964,35184:33521,35185:34907,35186:35424,35187:37613,35188:28082,35189:30123,35190:30410,35191:39365,35192:24742,35193:35585,35194:36234,35195:38322,35196:27022,35197:21421,35198:20870,35200:22290,35201:22576,35202:22852,35203:23476,35204:24310,35205:24616,35206:25513,35207:25588,35208:27839,35209:28436,35210:28814,35211:28948,35212:29017,35213:29141,35214:29503,35215:32257,35216:33398,35217:33489,35218:34199,35219:36960,35220:37467,35221:40219,35222:22633,35223:26044,35224:27738,35225:29989,35226:20985,35227:22830,35228:22885,35229:24448,35230:24540,35231:25276,35232:26106,35233:27178,35234:27431,35235:27572,35236:29579,35237:32705,35238:35158,35239:40236,35240:40206,35241:40644,35242:23713,35243:27798,35244:33659,35245:20740,35246:23627,35247:25014,35248:33222,35249:26742,35250:29281,35251:20057,35252:20474,35253:21368,35254:24681,35255:28201,35256:31311,35257:38899,35258:19979,35259:21270,35260:20206,35261:20309,35262:20285,35263:20385,35264:20339,35265:21152,35266:21487,35267:22025,35268:22799,35269:23233,35270:23478,35271:23521,35272:31185,35273:26247,35274:26524,35275:26550,35276:27468,35277:27827,35278:28779,35279:29634,35280:31117,35281:31166,35282:31292,35283:31623,35284:33457,35285:33499,35286:33540,35287:33655,35288:33775,35289:33747,35290:34662,35291:35506,35292:22057,35293:36008,35294:36838,35295:36942,35296:38686,35297:34442,35298:20420,35299:23784,35300:25105,35301:29273,35302:30011,35303:33253,35304:33469,35305:34558,35306:36032,35307:38597,35308:39187,35309:39381,35310:20171,35311:20250,35312:35299,35313:22238,35314:22602,35315:22730,35316:24315,35317:24555,35318:24618,35319:24724,35320:24674,35321:25040,35322:25106,35323:25296,35324:25913,35392:39745,35393:26214,35394:26800,35395:28023,35396:28784,35397:30028,35398:30342,35399:32117,35400:33445,35401:34809,35402:38283,35403:38542,35404:35997,35405:20977,35406:21182,35407:22806,35408:21683,35409:23475,35410:23830,35411:24936,35412:27010,35413:28079,35414:30861,35415:33995,35416:34903,35417:35442,35418:37799,35419:39608,35420:28012,35421:39336,35422:34521,35423:22435,35424:26623,35425:34510,35426:37390,35427:21123,35428:22151,35429:21508,35430:24275,35431:25313,35432:25785,35433:26684,35434:26680,35435:27579,35436:29554,35437:30906,35438:31339,35439:35226,35440:35282,35441:36203,35442:36611,35443:37101,35444:38307,35445:38548,35446:38761,35447:23398,35448:23731,35449:27005,35450:38989,35451:38990,35452:25499,35453:31520,35454:27179,35456:27263,35457:26806,35458:39949,35459:28511,35460:21106,35461:21917,35462:24688,35463:25324,35464:27963,35465:28167,35466:28369,35467:33883,35468:35088,35469:36676,35470:19988,35471:39993,35472:21494,35473:26907,35474:27194,35475:38788,35476:26666,35477:20828,35478:31427,35479:33970,35480:37340,35481:37772,35482:22107,35483:40232,35484:26658,35485:33541,35486:33841,35487:31909,35488:21e3,35489:33477,35490:29926,35491:20094,35492:20355,35493:20896,35494:23506,35495:21002,35496:21208,35497:21223,35498:24059,35499:21914,35500:22570,35501:23014,35502:23436,35503:23448,35504:23515,35505:24178,35506:24185,35507:24739,35508:24863,35509:24931,35510:25022,35511:25563,35512:25954,35513:26577,35514:26707,35515:26874,35516:27454,35517:27475,35518:27735,35519:28450,35520:28567,35521:28485,35522:29872,35523:29976,35524:30435,35525:30475,35526:31487,35527:31649,35528:31777,35529:32233,35530:32566,35531:32752,35532:32925,35533:33382,35534:33694,35535:35251,35536:35532,35537:36011,35538:36996,35539:37969,35540:38291,35541:38289,35542:38306,35543:38501,35544:38867,35545:39208,35546:33304,35547:20024,35548:21547,35549:23736,35550:24012,35551:29609,35552:30284,35553:30524,35554:23721,35555:32747,35556:36107,35557:38593,35558:38929,35559:38996,35560:39e3,35561:20225,35562:20238,35563:21361,35564:21916,35565:22120,35566:22522,35567:22855,35568:23305,35569:23492,35570:23696,35571:24076,35572:24190,35573:24524,35574:25582,35575:26426,35576:26071,35577:26082,35578:26399,35579:26827,35580:26820,35648:27231,35649:24112,35650:27589,35651:27671,35652:27773,35653:30079,35654:31048,35655:23395,35656:31232,35657:32e3,35658:24509,35659:35215,35660:35352,35661:36020,35662:36215,35663:36556,35664:36637,35665:39138,35666:39438,35667:39740,35668:20096,35669:20605,35670:20736,35671:22931,35672:23452,35673:25135,35674:25216,35675:25836,35676:27450,35677:29344,35678:30097,35679:31047,35680:32681,35681:34811,35682:35516,35683:35696,35684:25516,35685:33738,35686:38816,35687:21513,35688:21507,35689:21931,35690:26708,35691:27224,35692:35440,35693:30759,35694:26485,35695:40653,35696:21364,35697:23458,35698:33050,35699:34384,35700:36870,35701:19992,35702:20037,35703:20167,35704:20241,35705:21450,35706:21560,35707:23470,35708:24339,35709:24613,35710:25937,35712:26429,35713:27714,35714:27762,35715:27875,35716:28792,35717:29699,35718:31350,35719:31406,35720:31496,35721:32026,35722:31998,35723:32102,35724:26087,35725:29275,35726:21435,35727:23621,35728:24040,35729:25298,35730:25312,35731:25369,35732:28192,35733:34394,35734:35377,35735:36317,35736:37624,35737:28417,35738:31142,35739:39770,35740:20136,35741:20139,35742:20140,35743:20379,35744:20384,35745:20689,35746:20807,35747:31478,35748:20849,35749:20982,35750:21332,35751:21281,35752:21375,35753:21483,35754:21932,35755:22659,35756:23777,35757:24375,35758:24394,35759:24623,35760:24656,35761:24685,35762:25375,35763:25945,35764:27211,35765:27841,35766:29378,35767:29421,35768:30703,35769:33016,35770:33029,35771:33288,35772:34126,35773:37111,35774:37857,35775:38911,35776:39255,35777:39514,35778:20208,35779:20957,35780:23597,35781:26241,35782:26989,35783:23616,35784:26354,35785:26997,35786:29577,35787:26704,35788:31873,35789:20677,35790:21220,35791:22343,35792:24062,35793:37670,35794:26020,35795:27427,35796:27453,35797:29748,35798:31105,35799:31165,35800:31563,35801:32202,35802:33465,35803:33740,35804:34943,35805:35167,35806:35641,35807:36817,35808:37329,35809:21535,35810:37504,35811:20061,35812:20534,35813:21477,35814:21306,35815:29399,35816:29590,35817:30697,35818:33510,35819:36527,35820:39366,35821:39368,35822:39378,35823:20855,35824:24858,35825:34398,35826:21936,35827:31354,35828:20598,35829:23507,35830:36935,35831:38533,35832:20018,35833:27355,35834:37351,35835:23633,35836:23624,35904:25496,35905:31391,35906:27795,35907:38772,35908:36705,35909:31402,35910:29066,35911:38536,35912:31874,35913:26647,35914:32368,35915:26705,35916:37740,35917:21234,35918:21531,35919:34219,35920:35347,35921:32676,35922:36557,35923:37089,35924:21350,35925:34952,35926:31041,35927:20418,35928:20670,35929:21009,35930:20804,35931:21843,35932:22317,35933:29674,35934:22411,35935:22865,35936:24418,35937:24452,35938:24693,35939:24950,35940:24935,35941:25001,35942:25522,35943:25658,35944:25964,35945:26223,35946:26690,35947:28179,35948:30054,35949:31293,35950:31995,35951:32076,35952:32153,35953:32331,35954:32619,35955:33550,35956:33610,35957:34509,35958:35336,35959:35427,35960:35686,35961:36605,35962:38938,35963:40335,35964:33464,35965:36814,35966:39912,35968:21127,35969:25119,35970:25731,35971:28608,35972:38553,35973:26689,35974:20625,35975:27424,35976:27770,35977:28500,35978:31348,35979:32080,35980:34880,35981:35363,35982:26376,35983:20214,35984:20537,35985:20518,35986:20581,35987:20860,35988:21048,35989:21091,35990:21927,35991:22287,35992:22533,35993:23244,35994:24314,35995:25010,35996:25080,35997:25331,35998:25458,35999:26908,36e3:27177,36001:29309,36002:29356,36003:29486,36004:30740,36005:30831,36006:32121,36007:30476,36008:32937,36009:35211,36010:35609,36011:36066,36012:36562,36013:36963,36014:37749,36015:38522,36016:38997,36017:39443,36018:40568,36019:20803,36020:21407,36021:21427,36022:24187,36023:24358,36024:28187,36025:28304,36026:29572,36027:29694,36028:32067,36029:33335,36030:35328,36031:35578,36032:38480,36033:20046,36034:20491,36035:21476,36036:21628,36037:22266,36038:22993,36039:23396,36040:24049,36041:24235,36042:24359,36043:25144,36044:25925,36045:26543,36046:28246,36047:29392,36048:31946,36049:34996,36050:32929,36051:32993,36052:33776,36053:34382,36054:35463,36055:36328,36056:37431,36057:38599,36058:39015,36059:40723,36060:20116,36061:20114,36062:20237,36063:21320,36064:21577,36065:21566,36066:23087,36067:24460,36068:24481,36069:24735,36070:26791,36071:27278,36072:29786,36073:30849,36074:35486,36075:35492,36076:35703,36077:37264,36078:20062,36079:39881,36080:20132,36081:20348,36082:20399,36083:20505,36084:20502,36085:20809,36086:20844,36087:21151,36088:21177,36089:21246,36090:21402,36091:21475,36092:21521,36160:21518,36161:21897,36162:22353,36163:22434,36164:22909,36165:23380,36166:23389,36167:23439,36168:24037,36169:24039,36170:24055,36171:24184,36172:24195,36173:24218,36174:24247,36175:24344,36176:24658,36177:24908,36178:25239,36179:25304,36180:25511,36181:25915,36182:26114,36183:26179,36184:26356,36185:26477,36186:26657,36187:26775,36188:27083,36189:27743,36190:27946,36191:28009,36192:28207,36193:28317,36194:30002,36195:30343,36196:30828,36197:31295,36198:31968,36199:32005,36200:32024,36201:32094,36202:32177,36203:32789,36204:32771,36205:32943,36206:32945,36207:33108,36208:33167,36209:33322,36210:33618,36211:34892,36212:34913,36213:35611,36214:36002,36215:36092,36216:37066,36217:37237,36218:37489,36219:30783,36220:37628,36221:38308,36222:38477,36224:38917,36225:39321,36226:39640,36227:40251,36228:21083,36229:21163,36230:21495,36231:21512,36232:22741,36233:25335,36234:28640,36235:35946,36236:36703,36237:40633,36238:20811,36239:21051,36240:21578,36241:22269,36242:31296,36243:37239,36244:40288,36245:40658,36246:29508,36247:28425,36248:33136,36249:29969,36250:24573,36251:24794,36252:39592,36253:29403,36254:36796,36255:27492,36256:38915,36257:20170,36258:22256,36259:22372,36260:22718,36261:23130,36262:24680,36263:25031,36264:26127,36265:26118,36266:26681,36267:26801,36268:28151,36269:30165,36270:32058,36271:33390,36272:39746,36273:20123,36274:20304,36275:21449,36276:21766,36277:23919,36278:24038,36279:24046,36280:26619,36281:27801,36282:29811,36283:30722,36284:35408,36285:37782,36286:35039,36287:22352,36288:24231,36289:25387,36290:20661,36291:20652,36292:20877,36293:26368,36294:21705,36295:22622,36296:22971,36297:23472,36298:24425,36299:25165,36300:25505,36301:26685,36302:27507,36303:28168,36304:28797,36305:37319,36306:29312,36307:30741,36308:30758,36309:31085,36310:25998,36311:32048,36312:33756,36313:35009,36314:36617,36315:38555,36316:21092,36317:22312,36318:26448,36319:32618,36320:36001,36321:20916,36322:22338,36323:38442,36324:22586,36325:27018,36326:32948,36327:21682,36328:23822,36329:22524,36330:30869,36331:40442,36332:20316,36333:21066,36334:21643,36335:25662,36336:26152,36337:26388,36338:26613,36339:31364,36340:31574,36341:32034,36342:37679,36343:26716,36344:39853,36345:31545,36346:21273,36347:20874,36348:21047,36416:23519,36417:25334,36418:25774,36419:25830,36420:26413,36421:27578,36422:34217,36423:38609,36424:30352,36425:39894,36426:25420,36427:37638,36428:39851,36429:30399,36430:26194,36431:19977,36432:20632,36433:21442,36434:23665,36435:24808,36436:25746,36437:25955,36438:26719,36439:29158,36440:29642,36441:29987,36442:31639,36443:32386,36444:34453,36445:35715,36446:36059,36447:37240,36448:39184,36449:26028,36450:26283,36451:27531,36452:20181,36453:20180,36454:20282,36455:20351,36456:21050,36457:21496,36458:21490,36459:21987,36460:22235,36461:22763,36462:22987,36463:22985,36464:23039,36465:23376,36466:23629,36467:24066,36468:24107,36469:24535,36470:24605,36471:25351,36472:25903,36473:23388,36474:26031,36475:26045,36476:26088,36477:26525,36478:27490,36480:27515,36481:27663,36482:29509,36483:31049,36484:31169,36485:31992,36486:32025,36487:32043,36488:32930,36489:33026,36490:33267,36491:35222,36492:35422,36493:35433,36494:35430,36495:35468,36496:35566,36497:36039,36498:36060,36499:38604,36500:39164,36501:27503,36502:20107,36503:20284,36504:20365,36505:20816,36506:23383,36507:23546,36508:24904,36509:25345,36510:26178,36511:27425,36512:28363,36513:27835,36514:29246,36515:29885,36516:30164,36517:30913,36518:31034,36519:32780,36520:32819,36521:33258,36522:33940,36523:36766,36524:27728,36525:40575,36526:24335,36527:35672,36528:40235,36529:31482,36530:36600,36531:23437,36532:38635,36533:19971,36534:21489,36535:22519,36536:22833,36537:23241,36538:23460,36539:24713,36540:28287,36541:28422,36542:30142,36543:36074,36544:23455,36545:34048,36546:31712,36547:20594,36548:26612,36549:33437,36550:23649,36551:34122,36552:32286,36553:33294,36554:20889,36555:23556,36556:25448,36557:36198,36558:26012,36559:29038,36560:31038,36561:32023,36562:32773,36563:35613,36564:36554,36565:36974,36566:34503,36567:37034,36568:20511,36569:21242,36570:23610,36571:26451,36572:28796,36573:29237,36574:37196,36575:37320,36576:37675,36577:33509,36578:23490,36579:24369,36580:24825,36581:20027,36582:21462,36583:23432,36584:25163,36585:26417,36586:27530,36587:29417,36588:29664,36589:31278,36590:33131,36591:36259,36592:37202,36593:39318,36594:20754,36595:21463,36596:21610,36597:23551,36598:25480,36599:27193,36600:32172,36601:38656,36602:22234,36603:21454,36604:21608,36672:23447,36673:23601,36674:24030,36675:20462,36676:24833,36677:25342,36678:27954,36679:31168,36680:31179,36681:32066,36682:32333,36683:32722,36684:33261,36685:33311,36686:33936,36687:34886,36688:35186,36689:35728,36690:36468,36691:36655,36692:36913,36693:37195,36694:37228,36695:38598,36696:37276,36697:20160,36698:20303,36699:20805,36700:21313,36701:24467,36702:25102,36703:26580,36704:27713,36705:28171,36706:29539,36707:32294,36708:37325,36709:37507,36710:21460,36711:22809,36712:23487,36713:28113,36714:31069,36715:32302,36716:31899,36717:22654,36718:29087,36719:20986,36720:34899,36721:36848,36722:20426,36723:23803,36724:26149,36725:30636,36726:31459,36727:33308,36728:39423,36729:20934,36730:24490,36731:26092,36732:26991,36733:27529,36734:28147,36736:28310,36737:28516,36738:30462,36739:32020,36740:24033,36741:36981,36742:37255,36743:38918,36744:20966,36745:21021,36746:25152,36747:26257,36748:26329,36749:28186,36750:24246,36751:32210,36752:32626,36753:26360,36754:34223,36755:34295,36756:35576,36757:21161,36758:21465,36759:22899,36760:24207,36761:24464,36762:24661,36763:37604,36764:38500,36765:20663,36766:20767,36767:21213,36768:21280,36769:21319,36770:21484,36771:21736,36772:21830,36773:21809,36774:22039,36775:22888,36776:22974,36777:23100,36778:23477,36779:23558,36780:23567,36781:23569,36782:23578,36783:24196,36784:24202,36785:24288,36786:24432,36787:25215,36788:25220,36789:25307,36790:25484,36791:25463,36792:26119,36793:26124,36794:26157,36795:26230,36796:26494,36797:26786,36798:27167,36799:27189,36800:27836,36801:28040,36802:28169,36803:28248,36804:28988,36805:28966,36806:29031,36807:30151,36808:30465,36809:30813,36810:30977,36811:31077,36812:31216,36813:31456,36814:31505,36815:31911,36816:32057,36817:32918,36818:33750,36819:33931,36820:34121,36821:34909,36822:35059,36823:35359,36824:35388,36825:35412,36826:35443,36827:35937,36828:36062,36829:37284,36830:37478,36831:37758,36832:37912,36833:38556,36834:38808,36835:19978,36836:19976,36837:19998,36838:20055,36839:20887,36840:21104,36841:22478,36842:22580,36843:22732,36844:23330,36845:24120,36846:24773,36847:25854,36848:26465,36849:26454,36850:27972,36851:29366,36852:30067,36853:31331,36854:33976,36855:35698,36856:37304,36857:37664,36858:22065,36859:22516,36860:39166,36928:25325,36929:26893,36930:27542,36931:29165,36932:32340,36933:32887,36934:33394,36935:35302,36936:39135,36937:34645,36938:36785,36939:23611,36940:20280,36941:20449,36942:20405,36943:21767,36944:23072,36945:23517,36946:23529,36947:24515,36948:24910,36949:25391,36950:26032,36951:26187,36952:26862,36953:27035,36954:28024,36955:28145,36956:30003,36957:30137,36958:30495,36959:31070,36960:31206,36961:32051,36962:33251,36963:33455,36964:34218,36965:35242,36966:35386,36967:36523,36968:36763,36969:36914,36970:37341,36971:38663,36972:20154,36973:20161,36974:20995,36975:22645,36976:22764,36977:23563,36978:29978,36979:23613,36980:33102,36981:35338,36982:36805,36983:38499,36984:38765,36985:31525,36986:35535,36987:38920,36988:37218,36989:22259,36990:21416,36992:36887,36993:21561,36994:22402,36995:24101,36996:25512,36997:27700,36998:28810,36999:30561,37e3:31883,37001:32736,37002:34928,37003:36930,37004:37204,37005:37648,37006:37656,37007:38543,37008:29790,37009:39620,37010:23815,37011:23913,37012:25968,37013:26530,37014:36264,37015:38619,37016:25454,37017:26441,37018:26905,37019:33733,37020:38935,37021:38592,37022:35070,37023:28548,37024:25722,37025:23544,37026:19990,37027:28716,37028:30045,37029:26159,37030:20932,37031:21046,37032:21218,37033:22995,37034:24449,37035:24615,37036:25104,37037:25919,37038:25972,37039:26143,37040:26228,37041:26866,37042:26646,37043:27491,37044:28165,37045:29298,37046:29983,37047:30427,37048:31934,37049:32854,37050:22768,37051:35069,37052:35199,37053:35488,37054:35475,37055:35531,37056:36893,37057:37266,37058:38738,37059:38745,37060:25993,37061:31246,37062:33030,37063:38587,37064:24109,37065:24796,37066:25114,37067:26021,37068:26132,37069:26512,37070:30707,37071:31309,37072:31821,37073:32318,37074:33034,37075:36012,37076:36196,37077:36321,37078:36447,37079:30889,37080:20999,37081:25305,37082:25509,37083:25666,37084:25240,37085:35373,37086:31363,37087:31680,37088:35500,37089:38634,37090:32118,37091:33292,37092:34633,37093:20185,37094:20808,37095:21315,37096:21344,37097:23459,37098:23554,37099:23574,37100:24029,37101:25126,37102:25159,37103:25776,37104:26643,37105:26676,37106:27849,37107:27973,37108:27927,37109:26579,37110:28508,37111:29006,37112:29053,37113:26059,37114:31359,37115:31661,37116:32218,37184:32330,37185:32680,37186:33146,37187:33307,37188:33337,37189:34214,37190:35438,37191:36046,37192:36341,37193:36984,37194:36983,37195:37549,37196:37521,37197:38275,37198:39854,37199:21069,37200:21892,37201:28472,37202:28982,37203:20840,37204:31109,37205:32341,37206:33203,37207:31950,37208:22092,37209:22609,37210:23720,37211:25514,37212:26366,37213:26365,37214:26970,37215:29401,37216:30095,37217:30094,37218:30990,37219:31062,37220:31199,37221:31895,37222:32032,37223:32068,37224:34311,37225:35380,37226:38459,37227:36961,37228:40736,37229:20711,37230:21109,37231:21452,37232:21474,37233:20489,37234:21930,37235:22766,37236:22863,37237:29245,37238:23435,37239:23652,37240:21277,37241:24803,37242:24819,37243:25436,37244:25475,37245:25407,37246:25531,37248:25805,37249:26089,37250:26361,37251:24035,37252:27085,37253:27133,37254:28437,37255:29157,37256:20105,37257:30185,37258:30456,37259:31379,37260:31967,37261:32207,37262:32156,37263:32865,37264:33609,37265:33624,37266:33900,37267:33980,37268:34299,37269:35013,37270:36208,37271:36865,37272:36973,37273:37783,37274:38684,37275:39442,37276:20687,37277:22679,37278:24974,37279:33235,37280:34101,37281:36104,37282:36896,37283:20419,37284:20596,37285:21063,37286:21363,37287:24687,37288:25417,37289:26463,37290:28204,37291:36275,37292:36895,37293:20439,37294:23646,37295:36042,37296:26063,37297:32154,37298:21330,37299:34966,37300:20854,37301:25539,37302:23384,37303:23403,37304:23562,37305:25613,37306:26449,37307:36956,37308:20182,37309:22810,37310:22826,37311:27760,37312:35409,37313:21822,37314:22549,37315:22949,37316:24816,37317:25171,37318:26561,37319:33333,37320:26965,37321:38464,37322:39364,37323:39464,37324:20307,37325:22534,37326:23550,37327:32784,37328:23729,37329:24111,37330:24453,37331:24608,37332:24907,37333:25140,37334:26367,37335:27888,37336:28382,37337:32974,37338:33151,37339:33492,37340:34955,37341:36024,37342:36864,37343:36910,37344:38538,37345:40667,37346:39899,37347:20195,37348:21488,37349:22823,37350:31532,37351:37261,37352:38988,37353:40441,37354:28381,37355:28711,37356:21331,37357:21828,37358:23429,37359:25176,37360:25246,37361:25299,37362:27810,37363:28655,37364:29730,37365:35351,37366:37944,37367:28609,37368:35582,37369:33592,37370:20967,37371:34552,37372:21482,37440:21481,37441:20294,37442:36948,37443:36784,37444:22890,37445:33073,37446:24061,37447:31466,37448:36799,37449:26842,37450:35895,37451:29432,37452:40008,37453:27197,37454:35504,37455:20025,37456:21336,37457:22022,37458:22374,37459:25285,37460:25506,37461:26086,37462:27470,37463:28129,37464:28251,37465:28845,37466:30701,37467:31471,37468:31658,37469:32187,37470:32829,37471:32966,37472:34507,37473:35477,37474:37723,37475:22243,37476:22727,37477:24382,37478:26029,37479:26262,37480:27264,37481:27573,37482:30007,37483:35527,37484:20516,37485:30693,37486:22320,37487:24347,37488:24677,37489:26234,37490:27744,37491:30196,37492:31258,37493:32622,37494:33268,37495:34584,37496:36933,37497:39347,37498:31689,37499:30044,37500:31481,37501:31569,37502:33988,37504:36880,37505:31209,37506:31378,37507:33590,37508:23265,37509:30528,37510:20013,37511:20210,37512:23449,37513:24544,37514:25277,37515:26172,37516:26609,37517:27880,37518:34411,37519:34935,37520:35387,37521:37198,37522:37619,37523:39376,37524:27159,37525:28710,37526:29482,37527:33511,37528:33879,37529:36015,37530:19969,37531:20806,37532:20939,37533:21899,37534:23541,37535:24086,37536:24115,37537:24193,37538:24340,37539:24373,37540:24427,37541:24500,37542:25074,37543:25361,37544:26274,37545:26397,37546:28526,37547:29266,37548:30010,37549:30522,37550:32884,37551:33081,37552:33144,37553:34678,37554:35519,37555:35548,37556:36229,37557:36339,37558:37530,37559:38263,37560:38914,37561:40165,37562:21189,37563:25431,37564:30452,37565:26389,37566:27784,37567:29645,37568:36035,37569:37806,37570:38515,37571:27941,37572:22684,37573:26894,37574:27084,37575:36861,37576:37786,37577:30171,37578:36890,37579:22618,37580:26626,37581:25524,37582:27131,37583:20291,37584:28460,37585:26584,37586:36795,37587:34086,37588:32180,37589:37716,37590:26943,37591:28528,37592:22378,37593:22775,37594:23340,37595:32044,37596:29226,37597:21514,37598:37347,37599:40372,37600:20141,37601:20302,37602:20572,37603:20597,37604:21059,37605:35998,37606:21576,37607:22564,37608:23450,37609:24093,37610:24213,37611:24237,37612:24311,37613:24351,37614:24716,37615:25269,37616:25402,37617:25552,37618:26799,37619:27712,37620:30855,37621:31118,37622:31243,37623:32224,37624:33351,37625:35330,37626:35558,37627:36420,37628:36883,37696:37048,37697:37165,37698:37336,37699:40718,37700:27877,37701:25688,37702:25826,37703:25973,37704:28404,37705:30340,37706:31515,37707:36969,37708:37841,37709:28346,37710:21746,37711:24505,37712:25764,37713:36685,37714:36845,37715:37444,37716:20856,37717:22635,37718:22825,37719:23637,37720:24215,37721:28155,37722:32399,37723:29980,37724:36028,37725:36578,37726:39003,37727:28857,37728:20253,37729:27583,37730:28593,37731:3e4,37732:38651,37733:20814,37734:21520,37735:22581,37736:22615,37737:22956,37738:23648,37739:24466,37740:26007,37741:26460,37742:28193,37743:30331,37744:33759,37745:36077,37746:36884,37747:37117,37748:37709,37749:30757,37750:30778,37751:21162,37752:24230,37753:22303,37754:22900,37755:24594,37756:20498,37757:20826,37758:20908,37760:20941,37761:20992,37762:21776,37763:22612,37764:22616,37765:22871,37766:23445,37767:23798,37768:23947,37769:24764,37770:25237,37771:25645,37772:26481,37773:26691,37774:26812,37775:26847,37776:30423,37777:28120,37778:28271,37779:28059,37780:28783,37781:29128,37782:24403,37783:30168,37784:31095,37785:31561,37786:31572,37787:31570,37788:31958,37789:32113,37790:21040,37791:33891,37792:34153,37793:34276,37794:35342,37795:35588,37796:35910,37797:36367,37798:36867,37799:36879,37800:37913,37801:38518,37802:38957,37803:39472,37804:38360,37805:20685,37806:21205,37807:21516,37808:22530,37809:23566,37810:24999,37811:25758,37812:27934,37813:30643,37814:31461,37815:33012,37816:33796,37817:36947,37818:37509,37819:23776,37820:40199,37821:21311,37822:24471,37823:24499,37824:28060,37825:29305,37826:30563,37827:31167,37828:31716,37829:27602,37830:29420,37831:35501,37832:26627,37833:27233,37834:20984,37835:31361,37836:26932,37837:23626,37838:40182,37839:33515,37840:23493,37841:37193,37842:28702,37843:22136,37844:23663,37845:24775,37846:25958,37847:27788,37848:35930,37849:36929,37850:38931,37851:21585,37852:26311,37853:37389,37854:22856,37855:37027,37856:20869,37857:20045,37858:20970,37859:34201,37860:35598,37861:28760,37862:25466,37863:37707,37864:26978,37865:39348,37866:32260,37867:30071,37868:21335,37869:26976,37870:36575,37871:38627,37872:27741,37873:20108,37874:23612,37875:24336,37876:36841,37877:21250,37878:36049,37879:32905,37880:34425,37881:24319,37882:26085,37883:20083,37884:20837,37952:22914,37953:23615,37954:38894,37955:20219,37956:22922,37957:24525,37958:35469,37959:28641,37960:31152,37961:31074,37962:23527,37963:33905,37964:29483,37965:29105,37966:24180,37967:24565,37968:25467,37969:25754,37970:29123,37971:31896,37972:20035,37973:24316,37974:20043,37975:22492,37976:22178,37977:24745,37978:28611,37979:32013,37980:33021,37981:33075,37982:33215,37983:36786,37984:35223,37985:34468,37986:24052,37987:25226,37988:25773,37989:35207,37990:26487,37991:27874,37992:27966,37993:29750,37994:30772,37995:23110,37996:32629,37997:33453,37998:39340,37999:20467,38e3:24259,38001:25309,38002:25490,38003:25943,38004:26479,38005:30403,38006:29260,38007:32972,38008:32954,38009:36649,38010:37197,38011:20493,38012:22521,38013:23186,38014:26757,38016:26995,38017:29028,38018:29437,38019:36023,38020:22770,38021:36064,38022:38506,38023:36889,38024:34687,38025:31204,38026:30695,38027:33833,38028:20271,38029:21093,38030:21338,38031:25293,38032:26575,38033:27850,38034:30333,38035:31636,38036:31893,38037:33334,38038:34180,38039:36843,38040:26333,38041:28448,38042:29190,38043:32283,38044:33707,38045:39361,38046:40614,38047:20989,38048:31665,38049:30834,38050:31672,38051:32903,38052:31560,38053:27368,38054:24161,38055:32908,38056:30033,38057:30048,38058:20843,38059:37474,38060:28300,38061:30330,38062:37271,38063:39658,38064:20240,38065:32624,38066:25244,38067:31567,38068:38309,38069:40169,38070:22138,38071:22617,38072:34532,38073:38588,38074:20276,38075:21028,38076:21322,38077:21453,38078:21467,38079:24070,38080:25644,38081:26001,38082:26495,38083:27710,38084:27726,38085:29256,38086:29359,38087:29677,38088:30036,38089:32321,38090:33324,38091:34281,38092:36009,38093:31684,38094:37318,38095:29033,38096:38930,38097:39151,38098:25405,38099:26217,38100:30058,38101:30436,38102:30928,38103:34115,38104:34542,38105:21290,38106:21329,38107:21542,38108:22915,38109:24199,38110:24444,38111:24754,38112:25161,38113:25209,38114:25259,38115:26e3,38116:27604,38117:27852,38118:30130,38119:30382,38120:30865,38121:31192,38122:32203,38123:32631,38124:32933,38125:34987,38126:35513,38127:36027,38128:36991,38129:38750,38130:39131,38131:27147,38132:31800,38133:20633,38134:23614,38135:24494,38136:26503,38137:27608,38138:29749,38139:30473,38140:32654,38208:40763,38209:26570,38210:31255,38211:21305,38212:30091,38213:39661,38214:24422,38215:33181,38216:33777,38217:32920,38218:24380,38219:24517,38220:30050,38221:31558,38222:36924,38223:26727,38224:23019,38225:23195,38226:32016,38227:30334,38228:35628,38229:20469,38230:24426,38231:27161,38232:27703,38233:28418,38234:29922,38235:31080,38236:34920,38237:35413,38238:35961,38239:24287,38240:25551,38241:30149,38242:31186,38243:33495,38244:37672,38245:37618,38246:33948,38247:34541,38248:39981,38249:21697,38250:24428,38251:25996,38252:27996,38253:28693,38254:36007,38255:36051,38256:38971,38257:25935,38258:29942,38259:19981,38260:20184,38261:22496,38262:22827,38263:23142,38264:23500,38265:20904,38266:24067,38267:24220,38268:24598,38269:25206,38270:25975,38272:26023,38273:26222,38274:28014,38275:29238,38276:31526,38277:33104,38278:33178,38279:33433,38280:35676,38281:36e3,38282:36070,38283:36212,38284:38428,38285:38468,38286:20398,38287:25771,38288:27494,38289:33310,38290:33889,38291:34154,38292:37096,38293:23553,38294:26963,38295:39080,38296:33914,38297:34135,38298:20239,38299:21103,38300:24489,38301:24133,38302:26381,38303:31119,38304:33145,38305:35079,38306:35206,38307:28149,38308:24343,38309:25173,38310:27832,38311:20175,38312:29289,38313:39826,38314:20998,38315:21563,38316:22132,38317:22707,38318:24996,38319:25198,38320:28954,38321:22894,38322:31881,38323:31966,38324:32027,38325:38640,38326:25991,38327:32862,38328:19993,38329:20341,38330:20853,38331:22592,38332:24163,38333:24179,38334:24330,38335:26564,38336:20006,38337:34109,38338:38281,38339:38491,38340:31859,38341:38913,38342:20731,38343:22721,38344:30294,38345:30887,38346:21029,38347:30629,38348:34065,38349:31622,38350:20559,38351:22793,38352:29255,38353:31687,38354:32232,38355:36794,38356:36820,38357:36941,38358:20415,38359:21193,38360:23081,38361:24321,38362:38829,38363:20445,38364:33303,38365:37610,38366:22275,38367:25429,38368:27497,38369:29995,38370:35036,38371:36628,38372:31298,38373:21215,38374:22675,38375:24917,38376:25098,38377:26286,38378:27597,38379:31807,38380:33769,38381:20515,38382:20472,38383:21253,38384:21574,38385:22577,38386:22857,38387:23453,38388:23792,38389:23791,38390:23849,38391:24214,38392:25265,38393:25447,38394:25918,38395:26041,38396:26379,38464:27861,38465:27873,38466:28921,38467:30770,38468:32299,38469:32990,38470:33459,38471:33804,38472:34028,38473:34562,38474:35090,38475:35370,38476:35914,38477:37030,38478:37586,38479:39165,38480:40179,38481:40300,38482:20047,38483:20129,38484:20621,38485:21078,38486:22346,38487:22952,38488:24125,38489:24536,38490:24537,38491:25151,38492:26292,38493:26395,38494:26576,38495:26834,38496:20882,38497:32033,38498:32938,38499:33192,38500:35584,38501:35980,38502:36031,38503:37502,38504:38450,38505:21536,38506:38956,38507:21271,38508:20693,38509:21340,38510:22696,38511:25778,38512:26420,38513:29287,38514:30566,38515:31302,38516:37350,38517:21187,38518:27809,38519:27526,38520:22528,38521:24140,38522:22868,38523:26412,38524:32763,38525:20961,38526:30406,38528:25705,38529:30952,38530:39764,38531:40635,38532:22475,38533:22969,38534:26151,38535:26522,38536:27598,38537:21737,38538:27097,38539:24149,38540:33180,38541:26517,38542:39850,38543:26622,38544:40018,38545:26717,38546:20134,38547:20451,38548:21448,38549:25273,38550:26411,38551:27819,38552:36804,38553:20397,38554:32365,38555:40639,38556:19975,38557:24930,38558:28288,38559:28459,38560:34067,38561:21619,38562:26410,38563:39749,38564:24051,38565:31637,38566:23724,38567:23494,38568:34588,38569:28234,38570:34001,38571:31252,38572:33032,38573:22937,38574:31885,38575:27665,38576:30496,38577:21209,38578:22818,38579:28961,38580:29279,38581:30683,38582:38695,38583:40289,38584:26891,38585:23167,38586:23064,38587:20901,38588:21517,38589:21629,38590:26126,38591:30431,38592:36855,38593:37528,38594:40180,38595:23018,38596:29277,38597:28357,38598:20813,38599:26825,38600:32191,38601:32236,38602:38754,38603:40634,38604:25720,38605:27169,38606:33538,38607:22916,38608:23391,38609:27611,38610:29467,38611:30450,38612:32178,38613:32791,38614:33945,38615:20786,38616:26408,38617:40665,38618:30446,38619:26466,38620:21247,38621:39173,38622:23588,38623:25147,38624:31870,38625:36016,38626:21839,38627:24758,38628:32011,38629:38272,38630:21249,38631:20063,38632:20918,38633:22812,38634:29242,38635:32822,38636:37326,38637:24357,38638:30690,38639:21380,38640:24441,38641:32004,38642:34220,38643:35379,38644:36493,38645:38742,38646:26611,38647:34222,38648:37971,38649:24841,38650:24840,38651:27833,38652:30290,38720:35565,38721:36664,38722:21807,38723:20305,38724:20778,38725:21191,38726:21451,38727:23461,38728:24189,38729:24736,38730:24962,38731:25558,38732:26377,38733:26586,38734:28263,38735:28044,38736:29494,38737:29495,38738:30001,38739:31056,38740:35029,38741:35480,38742:36938,38743:37009,38744:37109,38745:38596,38746:34701,38747:22805,38748:20104,38749:20313,38750:19982,38751:35465,38752:36671,38753:38928,38754:20653,38755:24188,38756:22934,38757:23481,38758:24248,38759:25562,38760:25594,38761:25793,38762:26332,38763:26954,38764:27096,38765:27915,38766:28342,38767:29076,38768:29992,38769:31407,38770:32650,38771:32768,38772:33865,38773:33993,38774:35201,38775:35617,38776:36362,38777:36965,38778:38525,38779:39178,38780:24958,38781:25233,38782:27442,38784:27779,38785:28020,38786:32716,38787:32764,38788:28096,38789:32645,38790:34746,38791:35064,38792:26469,38793:33713,38794:38972,38795:38647,38796:27931,38797:32097,38798:33853,38799:37226,38800:20081,38801:21365,38802:23888,38803:27396,38804:28651,38805:34253,38806:34349,38807:35239,38808:21033,38809:21519,38810:23653,38811:26446,38812:26792,38813:29702,38814:29827,38815:30178,38816:35023,38817:35041,38818:37324,38819:38626,38820:38520,38821:24459,38822:29575,38823:31435,38824:33870,38825:25504,38826:30053,38827:21129,38828:27969,38829:28316,38830:29705,38831:30041,38832:30827,38833:31890,38834:38534,38835:31452,38836:40845,38837:20406,38838:24942,38839:26053,38840:34396,38841:20102,38842:20142,38843:20698,38844:20001,38845:20940,38846:23534,38847:26009,38848:26753,38849:28092,38850:29471,38851:30274,38852:30637,38853:31260,38854:31975,38855:33391,38856:35538,38857:36988,38858:37327,38859:38517,38860:38936,38861:21147,38862:32209,38863:20523,38864:21400,38865:26519,38866:28107,38867:29136,38868:29747,38869:33256,38870:36650,38871:38563,38872:40023,38873:40607,38874:29792,38875:22593,38876:28057,38877:32047,38878:39006,38879:20196,38880:20278,38881:20363,38882:20919,38883:21169,38884:23994,38885:24604,38886:29618,38887:31036,38888:33491,38889:37428,38890:38583,38891:38646,38892:38666,38893:40599,38894:40802,38895:26278,38896:27508,38897:21015,38898:21155,38899:28872,38900:35010,38901:24265,38902:24651,38903:24976,38904:28451,38905:29001,38906:31806,38907:32244,38908:32879,38976:34030,38977:36899,38978:37676,38979:21570,38980:39791,38981:27347,38982:28809,38983:36034,38984:36335,38985:38706,38986:21172,38987:23105,38988:24266,38989:24324,38990:26391,38991:27004,38992:27028,38993:28010,38994:28431,38995:29282,38996:29436,38997:31725,38998:32769,38999:32894,39e3:34635,39001:37070,39002:20845,39003:40595,39004:31108,39005:32907,39006:37682,39007:35542,39008:20525,39009:21644,39010:35441,39011:27498,39012:36036,39013:33031,39014:24785,39015:26528,39016:40434,39017:20121,39018:20120,39019:39952,39020:35435,39021:34241,39022:34152,39023:26880,39024:28286,39025:30871,39026:33109,39071:24332,39072:19984,39073:19989,39074:20010,39075:20017,39076:20022,39077:20028,39078:20031,39079:20034,39080:20054,39081:20056,39082:20098,39083:20101,39084:35947,39085:20106,39086:33298,39087:24333,39088:20110,39089:20126,39090:20127,39091:20128,39092:20130,39093:20144,39094:20147,39095:20150,39096:20174,39097:20173,39098:20164,39099:20166,39100:20162,39101:20183,39102:20190,39103:20205,39104:20191,39105:20215,39106:20233,39107:20314,39108:20272,39109:20315,39110:20317,39111:20311,39112:20295,39113:20342,39114:20360,39115:20367,39116:20376,39117:20347,39118:20329,39119:20336,39120:20369,39121:20335,39122:20358,39123:20374,39124:20760,39125:20436,39126:20447,39127:20430,39128:20440,39129:20443,39130:20433,39131:20442,39132:20432,39133:20452,39134:20453,39135:20506,39136:20520,39137:20500,39138:20522,39139:20517,39140:20485,39141:20252,39142:20470,39143:20513,39144:20521,39145:20524,39146:20478,39147:20463,39148:20497,39149:20486,39150:20547,39151:20551,39152:26371,39153:20565,39154:20560,39155:20552,39156:20570,39157:20566,39158:20588,39159:20600,39160:20608,39161:20634,39162:20613,39163:20660,39164:20658,39232:20681,39233:20682,39234:20659,39235:20674,39236:20694,39237:20702,39238:20709,39239:20717,39240:20707,39241:20718,39242:20729,39243:20725,39244:20745,39245:20737,39246:20738,39247:20758,39248:20757,39249:20756,39250:20762,39251:20769,39252:20794,39253:20791,39254:20796,39255:20795,39256:20799,39257:20800,39258:20818,39259:20812,39260:20820,39261:20834,39262:31480,39263:20841,39264:20842,39265:20846,39266:20864,39267:20866,39268:22232,39269:20876,39270:20873,39271:20879,39272:20881,39273:20883,39274:20885,39275:20886,39276:20900,39277:20902,39278:20898,39279:20905,39280:20906,39281:20907,39282:20915,39283:20913,39284:20914,39285:20912,39286:20917,39287:20925,39288:20933,39289:20937,39290:20955,39291:20960,39292:34389,39293:20969,39294:20973,39296:20976,39297:20981,39298:20990,39299:20996,39300:21003,39301:21012,39302:21006,39303:21031,39304:21034,39305:21038,39306:21043,39307:21049,39308:21071,39309:21060,39310:21067,39311:21068,39312:21086,39313:21076,39314:21098,39315:21108,39316:21097,39317:21107,39318:21119,39319:21117,39320:21133,39321:21140,39322:21138,39323:21105,39324:21128,39325:21137,39326:36776,39327:36775,39328:21164,39329:21165,39330:21180,39331:21173,39332:21185,39333:21197,39334:21207,39335:21214,39336:21219,39337:21222,39338:39149,39339:21216,39340:21235,39341:21237,39342:21240,39343:21241,39344:21254,39345:21256,39346:30008,39347:21261,39348:21264,39349:21263,39350:21269,39351:21274,39352:21283,39353:21295,39354:21297,39355:21299,39356:21304,39357:21312,39358:21318,39359:21317,39360:19991,39361:21321,39362:21325,39363:20950,39364:21342,39365:21353,39366:21358,39367:22808,39368:21371,39369:21367,39370:21378,39371:21398,39372:21408,39373:21414,39374:21413,39375:21422,39376:21424,39377:21430,39378:21443,39379:31762,39380:38617,39381:21471,39382:26364,39383:29166,39384:21486,39385:21480,39386:21485,39387:21498,39388:21505,39389:21565,39390:21568,39391:21548,39392:21549,39393:21564,39394:21550,39395:21558,39396:21545,39397:21533,39398:21582,39399:21647,39400:21621,39401:21646,39402:21599,39403:21617,39404:21623,39405:21616,39406:21650,39407:21627,39408:21632,39409:21622,39410:21636,39411:21648,39412:21638,39413:21703,39414:21666,39415:21688,39416:21669,39417:21676,39418:21700,39419:21704,39420:21672,39488:21675,39489:21698,39490:21668,39491:21694,39492:21692,39493:21720,39494:21733,39495:21734,39496:21775,39497:21780,39498:21757,39499:21742,39500:21741,39501:21754,39502:21730,39503:21817,39504:21824,39505:21859,39506:21836,39507:21806,39508:21852,39509:21829,39510:21846,39511:21847,39512:21816,39513:21811,39514:21853,39515:21913,39516:21888,39517:21679,39518:21898,39519:21919,39520:21883,39521:21886,39522:21912,39523:21918,39524:21934,39525:21884,39526:21891,39527:21929,39528:21895,39529:21928,39530:21978,39531:21957,39532:21983,39533:21956,39534:21980,39535:21988,39536:21972,39537:22036,39538:22007,39539:22038,39540:22014,39541:22013,39542:22043,39543:22009,39544:22094,39545:22096,39546:29151,39547:22068,39548:22070,39549:22066,39550:22072,39552:22123,39553:22116,39554:22063,39555:22124,39556:22122,39557:22150,39558:22144,39559:22154,39560:22176,39561:22164,39562:22159,39563:22181,39564:22190,39565:22198,39566:22196,39567:22210,39568:22204,39569:22209,39570:22211,39571:22208,39572:22216,39573:22222,39574:22225,39575:22227,39576:22231,39577:22254,39578:22265,39579:22272,39580:22271,39581:22276,39582:22281,39583:22280,39584:22283,39585:22285,39586:22291,39587:22296,39588:22294,39589:21959,39590:22300,39591:22310,39592:22327,39593:22328,39594:22350,39595:22331,39596:22336,39597:22351,39598:22377,39599:22464,39600:22408,39601:22369,39602:22399,39603:22409,39604:22419,39605:22432,39606:22451,39607:22436,39608:22442,39609:22448,39610:22467,39611:22470,39612:22484,39613:22482,39614:22483,39615:22538,39616:22486,39617:22499,39618:22539,39619:22553,39620:22557,39621:22642,39622:22561,39623:22626,39624:22603,39625:22640,39626:27584,39627:22610,39628:22589,39629:22649,39630:22661,39631:22713,39632:22687,39633:22699,39634:22714,39635:22750,39636:22715,39637:22712,39638:22702,39639:22725,39640:22739,39641:22737,39642:22743,39643:22745,39644:22744,39645:22757,39646:22748,39647:22756,39648:22751,39649:22767,39650:22778,39651:22777,39652:22779,39653:22780,39654:22781,39655:22786,39656:22794,39657:22800,39658:22811,39659:26790,39660:22821,39661:22828,39662:22829,39663:22834,39664:22840,39665:22846,39666:31442,39667:22869,39668:22864,39669:22862,39670:22874,39671:22872,39672:22882,39673:22880,39674:22887,39675:22892,39676:22889,39744:22904,39745:22913,39746:22941,39747:20318,39748:20395,39749:22947,39750:22962,39751:22982,39752:23016,39753:23004,39754:22925,39755:23001,39756:23002,39757:23077,39758:23071,39759:23057,39760:23068,39761:23049,39762:23066,39763:23104,39764:23148,39765:23113,39766:23093,39767:23094,39768:23138,39769:23146,39770:23194,39771:23228,39772:23230,39773:23243,39774:23234,39775:23229,39776:23267,39777:23255,39778:23270,39779:23273,39780:23254,39781:23290,39782:23291,39783:23308,39784:23307,39785:23318,39786:23346,39787:23248,39788:23338,39789:23350,39790:23358,39791:23363,39792:23365,39793:23360,39794:23377,39795:23381,39796:23386,39797:23387,39798:23397,39799:23401,39800:23408,39801:23411,39802:23413,39803:23416,39804:25992,39805:23418,39806:23424,39808:23427,39809:23462,39810:23480,39811:23491,39812:23495,39813:23497,39814:23508,39815:23504,39816:23524,39817:23526,39818:23522,39819:23518,39820:23525,39821:23531,39822:23536,39823:23542,39824:23539,39825:23557,39826:23559,39827:23560,39828:23565,39829:23571,39830:23584,39831:23586,39832:23592,39833:23608,39834:23609,39835:23617,39836:23622,39837:23630,39838:23635,39839:23632,39840:23631,39841:23409,39842:23660,39843:23662,39844:20066,39845:23670,39846:23673,39847:23692,39848:23697,39849:23700,39850:22939,39851:23723,39852:23739,39853:23734,39854:23740,39855:23735,39856:23749,39857:23742,39858:23751,39859:23769,39860:23785,39861:23805,39862:23802,39863:23789,39864:23948,39865:23786,39866:23819,39867:23829,39868:23831,39869:23900,39870:23839,39871:23835,39872:23825,39873:23828,39874:23842,39875:23834,39876:23833,39877:23832,39878:23884,39879:23890,39880:23886,39881:23883,39882:23916,39883:23923,39884:23926,39885:23943,39886:23940,39887:23938,39888:23970,39889:23965,39890:23980,39891:23982,39892:23997,39893:23952,39894:23991,39895:23996,39896:24009,39897:24013,39898:24019,39899:24018,39900:24022,39901:24027,39902:24043,39903:24050,39904:24053,39905:24075,39906:24090,39907:24089,39908:24081,39909:24091,39910:24118,39911:24119,39912:24132,39913:24131,39914:24128,39915:24142,39916:24151,39917:24148,39918:24159,39919:24162,39920:24164,39921:24135,39922:24181,39923:24182,39924:24186,39925:40636,39926:24191,39927:24224,39928:24257,39929:24258,39930:24264,39931:24272,39932:24271,4e4:24278,40001:24291,40002:24285,40003:24282,40004:24283,40005:24290,40006:24289,40007:24296,40008:24297,40009:24300,40010:24305,40011:24307,40012:24304,40013:24308,40014:24312,40015:24318,40016:24323,40017:24329,40018:24413,40019:24412,40020:24331,40021:24337,40022:24342,40023:24361,40024:24365,40025:24376,40026:24385,40027:24392,40028:24396,40029:24398,40030:24367,40031:24401,40032:24406,40033:24407,40034:24409,40035:24417,40036:24429,40037:24435,40038:24439,40039:24451,40040:24450,40041:24447,40042:24458,40043:24456,40044:24465,40045:24455,40046:24478,40047:24473,40048:24472,40049:24480,40050:24488,40051:24493,40052:24508,40053:24534,40054:24571,40055:24548,40056:24568,40057:24561,40058:24541,40059:24755,40060:24575,40061:24609,40062:24672,40064:24601,40065:24592,40066:24617,40067:24590,40068:24625,40069:24603,40070:24597,40071:24619,40072:24614,40073:24591,40074:24634,40075:24666,40076:24641,40077:24682,40078:24695,40079:24671,40080:24650,40081:24646,40082:24653,40083:24675,40084:24643,40085:24676,40086:24642,40087:24684,40088:24683,40089:24665,40090:24705,40091:24717,40092:24807,40093:24707,40094:24730,40095:24708,40096:24731,40097:24726,40098:24727,40099:24722,40100:24743,40101:24715,40102:24801,40103:24760,40104:24800,40105:24787,40106:24756,40107:24560,40108:24765,40109:24774,40110:24757,40111:24792,40112:24909,40113:24853,40114:24838,40115:24822,40116:24823,40117:24832,40118:24820,40119:24826,40120:24835,40121:24865,40122:24827,40123:24817,40124:24845,40125:24846,40126:24903,40127:24894,40128:24872,40129:24871,40130:24906,40131:24895,40132:24892,40133:24876,40134:24884,40135:24893,40136:24898,40137:24900,40138:24947,40139:24951,40140:24920,40141:24921,40142:24922,40143:24939,40144:24948,40145:24943,40146:24933,40147:24945,40148:24927,40149:24925,40150:24915,40151:24949,40152:24985,40153:24982,40154:24967,40155:25004,40156:24980,40157:24986,40158:24970,40159:24977,40160:25003,40161:25006,40162:25036,40163:25034,40164:25033,40165:25079,40166:25032,40167:25027,40168:25030,40169:25018,40170:25035,40171:32633,40172:25037,40173:25062,40174:25059,40175:25078,40176:25082,40177:25076,40178:25087,40179:25085,40180:25084,40181:25086,40182:25088,40183:25096,40184:25097,40185:25101,40186:25100,40187:25108,40188:25115,40256:25118,40257:25121,40258:25130,40259:25134,40260:25136,40261:25138,40262:25139,40263:25153,40264:25166,40265:25182,40266:25187,40267:25179,40268:25184,40269:25192,40270:25212,40271:25218,40272:25225,40273:25214,40274:25234,40275:25235,40276:25238,40277:25300,40278:25219,40279:25236,40280:25303,40281:25297,40282:25275,40283:25295,40284:25343,40285:25286,40286:25812,40287:25288,40288:25308,40289:25292,40290:25290,40291:25282,40292:25287,40293:25243,40294:25289,40295:25356,40296:25326,40297:25329,40298:25383,40299:25346,40300:25352,40301:25327,40302:25333,40303:25424,40304:25406,40305:25421,40306:25628,40307:25423,40308:25494,40309:25486,40310:25472,40311:25515,40312:25462,40313:25507,40314:25487,40315:25481,40316:25503,40317:25525,40318:25451,40320:25449,40321:25534,40322:25577,40323:25536,40324:25542,40325:25571,40326:25545,40327:25554,40328:25590,40329:25540,40330:25622,40331:25652,40332:25606,40333:25619,40334:25638,40335:25654,40336:25885,40337:25623,40338:25640,40339:25615,40340:25703,40341:25711,40342:25718,40343:25678,40344:25898,40345:25749,40346:25747,40347:25765,40348:25769,40349:25736,40350:25788,40351:25818,40352:25810,40353:25797,40354:25799,40355:25787,40356:25816,40357:25794,40358:25841,40359:25831,40360:33289,40361:25824,40362:25825,40363:25260,40364:25827,40365:25839,40366:25900,40367:25846,40368:25844,40369:25842,40370:25850,40371:25856,40372:25853,40373:25880,40374:25884,40375:25861,40376:25892,40377:25891,40378:25899,40379:25908,40380:25909,40381:25911,40382:25910,40383:25912,40384:30027,40385:25928,40386:25942,40387:25941,40388:25933,40389:25944,40390:25950,40391:25949,40392:25970,40393:25976,40394:25986,40395:25987,40396:35722,40397:26011,40398:26015,40399:26027,40400:26039,40401:26051,40402:26054,40403:26049,40404:26052,40405:26060,40406:26066,40407:26075,40408:26073,40409:26080,40410:26081,40411:26097,40412:26482,40413:26122,40414:26115,40415:26107,40416:26483,40417:26165,40418:26166,40419:26164,40420:26140,40421:26191,40422:26180,40423:26185,40424:26177,40425:26206,40426:26205,40427:26212,40428:26215,40429:26216,40430:26207,40431:26210,40432:26224,40433:26243,40434:26248,40435:26254,40436:26249,40437:26244,40438:26264,40439:26269,40440:26305,40441:26297,40442:26313,40443:26302,40444:26300,40512:26308,40513:26296,40514:26326,40515:26330,40516:26336,40517:26175,40518:26342,40519:26345,40520:26352,40521:26357,40522:26359,40523:26383,40524:26390,40525:26398,40526:26406,40527:26407,40528:38712,40529:26414,40530:26431,40531:26422,40532:26433,40533:26424,40534:26423,40535:26438,40536:26462,40537:26464,40538:26457,40539:26467,40540:26468,40541:26505,40542:26480,40543:26537,40544:26492,40545:26474,40546:26508,40547:26507,40548:26534,40549:26529,40550:26501,40551:26551,40552:26607,40553:26548,40554:26604,40555:26547,40556:26601,40557:26552,40558:26596,40559:26590,40560:26589,40561:26594,40562:26606,40563:26553,40564:26574,40565:26566,40566:26599,40567:27292,40568:26654,40569:26694,40570:26665,40571:26688,40572:26701,40573:26674,40574:26702,40576:26803,40577:26667,40578:26713,40579:26723,40580:26743,40581:26751,40582:26783,40583:26767,40584:26797,40585:26772,40586:26781,40587:26779,40588:26755,40589:27310,40590:26809,40591:26740,40592:26805,40593:26784,40594:26810,40595:26895,40596:26765,40597:26750,40598:26881,40599:26826,40600:26888,40601:26840,40602:26914,40603:26918,40604:26849,40605:26892,40606:26829,40607:26836,40608:26855,40609:26837,40610:26934,40611:26898,40612:26884,40613:26839,40614:26851,40615:26917,40616:26873,40617:26848,40618:26863,40619:26920,40620:26922,40621:26906,40622:26915,40623:26913,40624:26822,40625:27001,40626:26999,40627:26972,40628:27e3,40629:26987,40630:26964,40631:27006,40632:26990,40633:26937,40634:26996,40635:26941,40636:26969,40637:26928,40638:26977,40639:26974,40640:26973,40641:27009,40642:26986,40643:27058,40644:27054,40645:27088,40646:27071,40647:27073,40648:27091,40649:27070,40650:27086,40651:23528,40652:27082,40653:27101,40654:27067,40655:27075,40656:27047,40657:27182,40658:27025,40659:27040,40660:27036,40661:27029,40662:27060,40663:27102,40664:27112,40665:27138,40666:27163,40667:27135,40668:27402,40669:27129,40670:27122,40671:27111,40672:27141,40673:27057,40674:27166,40675:27117,40676:27156,40677:27115,40678:27146,40679:27154,40680:27329,40681:27171,40682:27155,40683:27204,40684:27148,40685:27250,40686:27190,40687:27256,40688:27207,40689:27234,40690:27225,40691:27238,40692:27208,40693:27192,40694:27170,40695:27280,40696:27277,40697:27296,40698:27268,40699:27298,40700:27299,40768:27287,40769:34327,40770:27323,40771:27331,40772:27330,40773:27320,40774:27315,40775:27308,40776:27358,40777:27345,40778:27359,40779:27306,40780:27354,40781:27370,40782:27387,40783:27397,40784:34326,40785:27386,40786:27410,40787:27414,40788:39729,40789:27423,40790:27448,40791:27447,40792:30428,40793:27449,40794:39150,40795:27463,40796:27459,40797:27465,40798:27472,40799:27481,40800:27476,40801:27483,40802:27487,40803:27489,40804:27512,40805:27513,40806:27519,40807:27520,40808:27524,40809:27523,40810:27533,40811:27544,40812:27541,40813:27550,40814:27556,40815:27562,40816:27563,40817:27567,40818:27570,40819:27569,40820:27571,40821:27575,40822:27580,40823:27590,40824:27595,40825:27603,40826:27615,40827:27628,40828:27627,40829:27635,40830:27631,40832:40638,40833:27656,40834:27667,40835:27668,40836:27675,40837:27684,40838:27683,40839:27742,40840:27733,40841:27746,40842:27754,40843:27778,40844:27789,40845:27802,40846:27777,40847:27803,40848:27774,40849:27752,40850:27763,40851:27794,40852:27792,40853:27844,40854:27889,40855:27859,40856:27837,40857:27863,40858:27845,40859:27869,40860:27822,40861:27825,40862:27838,40863:27834,40864:27867,40865:27887,40866:27865,40867:27882,40868:27935,40869:34893,40870:27958,40871:27947,40872:27965,40873:27960,40874:27929,40875:27957,40876:27955,40877:27922,40878:27916,40879:28003,40880:28051,40881:28004,40882:27994,40883:28025,40884:27993,40885:28046,40886:28053,40887:28644,40888:28037,40889:28153,40890:28181,40891:28170,40892:28085,40893:28103,40894:28134,40895:28088,40896:28102,40897:28140,40898:28126,40899:28108,40900:28136,40901:28114,40902:28101,40903:28154,40904:28121,40905:28132,40906:28117,40907:28138,40908:28142,40909:28205,40910:28270,40911:28206,40912:28185,40913:28274,40914:28255,40915:28222,40916:28195,40917:28267,40918:28203,40919:28278,40920:28237,40921:28191,40922:28227,40923:28218,40924:28238,40925:28196,40926:28415,40927:28189,40928:28216,40929:28290,40930:28330,40931:28312,40932:28361,40933:28343,40934:28371,40935:28349,40936:28335,40937:28356,40938:28338,40939:28372,40940:28373,40941:28303,40942:28325,40943:28354,40944:28319,40945:28481,40946:28433,40947:28748,40948:28396,40949:28408,40950:28414,40951:28479,40952:28402,40953:28465,40954:28399,40955:28466,40956:28364,161:65377,162:65378,163:65379,164:65380,165:65381,166:65382,167:65383,168:65384,169:65385,170:65386,171:65387,172:65388,173:65389,174:65390,175:65391,176:65392,177:65393,178:65394,179:65395,180:65396,181:65397,182:65398,183:65399,184:65400,185:65401,186:65402,187:65403,188:65404,189:65405,190:65406,191:65407,192:65408,193:65409,194:65410,195:65411,196:65412,197:65413,198:65414,199:65415,200:65416,201:65417,202:65418,203:65419,204:65420,205:65421,206:65422,207:65423,208:65424,209:65425,210:65426,211:65427,212:65428,213:65429,214:65430,215:65431,216:65432,217:65433,218:65434,219:65435,220:65436,221:65437,222:65438,223:65439,57408:28478,57409:28435,57410:28407,57411:28550,57412:28538,57413:28536,57414:28545,57415:28544,57416:28527,57417:28507,57418:28659,57419:28525,57420:28546,57421:28540,57422:28504,57423:28558,57424:28561,57425:28610,57426:28518,57427:28595,57428:28579,57429:28577,57430:28580,57431:28601,57432:28614,57433:28586,57434:28639,57435:28629,57436:28652,57437:28628,57438:28632,57439:28657,57440:28654,57441:28635,57442:28681,57443:28683,57444:28666,57445:28689,57446:28673,57447:28687,57448:28670,57449:28699,57450:28698,57451:28532,57452:28701,57453:28696,57454:28703,57455:28720,57456:28734,57457:28722,57458:28753,57459:28771,57460:28825,57461:28818,57462:28847,57463:28913,57464:28844,57465:28856,57466:28851,57467:28846,57468:28895,57469:28875,57470:28893,57472:28889,57473:28937,57474:28925,57475:28956,57476:28953,57477:29029,57478:29013,57479:29064,57480:29030,57481:29026,57482:29004,57483:29014,57484:29036,57485:29071,57486:29179,57487:29060,57488:29077,57489:29096,57490:29100,57491:29143,57492:29113,57493:29118,57494:29138,57495:29129,57496:29140,57497:29134,57498:29152,57499:29164,57500:29159,57501:29173,57502:29180,57503:29177,57504:29183,57505:29197,57506:29200,57507:29211,57508:29224,57509:29229,57510:29228,57511:29232,57512:29234,57513:29243,57514:29244,57515:29247,57516:29248,57517:29254,57518:29259,57519:29272,57520:29300,57521:29310,57522:29314,57523:29313,57524:29319,57525:29330,57526:29334,57527:29346,57528:29351,57529:29369,57530:29362,57531:29379,57532:29382,57533:29380,57534:29390,57535:29394,57536:29410,57537:29408,57538:29409,57539:29433,57540:29431,57541:20495,57542:29463,57543:29450,57544:29468,57545:29462,57546:29469,57547:29492,57548:29487,57549:29481,57550:29477,57551:29502,57552:29518,57553:29519,57554:40664,57555:29527,57556:29546,57557:29544,57558:29552,57559:29560,57560:29557,57561:29563,57562:29562,57563:29640,57564:29619,57565:29646,57566:29627,57567:29632,57568:29669,57569:29678,57570:29662,57571:29858,57572:29701,57573:29807,57574:29733,57575:29688,57576:29746,57577:29754,57578:29781,57579:29759,57580:29791,57581:29785,57582:29761,57583:29788,57584:29801,57585:29808,57586:29795,57587:29802,57588:29814,57589:29822,57590:29835,57591:29854,57592:29863,57593:29898,57594:29903,57595:29908,57596:29681,57664:29920,57665:29923,57666:29927,57667:29929,57668:29934,57669:29938,57670:29936,57671:29937,57672:29944,57673:29943,57674:29956,57675:29955,57676:29957,57677:29964,57678:29966,57679:29965,57680:29973,57681:29971,57682:29982,57683:29990,57684:29996,57685:30012,57686:30020,57687:30029,57688:30026,57689:30025,57690:30043,57691:30022,57692:30042,57693:30057,57694:30052,57695:30055,57696:30059,57697:30061,57698:30072,57699:30070,57700:30086,57701:30087,57702:30068,57703:30090,57704:30089,57705:30082,57706:30100,57707:30106,57708:30109,57709:30117,57710:30115,57711:30146,57712:30131,57713:30147,57714:30133,57715:30141,57716:30136,57717:30140,57718:30129,57719:30157,57720:30154,57721:30162,57722:30169,57723:30179,57724:30174,57725:30206,57726:30207,57728:30204,57729:30209,57730:30192,57731:30202,57732:30194,57733:30195,57734:30219,57735:30221,57736:30217,57737:30239,57738:30247,57739:30240,57740:30241,57741:30242,57742:30244,57743:30260,57744:30256,57745:30267,57746:30279,57747:30280,57748:30278,57749:30300,57750:30296,57751:30305,57752:30306,57753:30312,57754:30313,57755:30314,57756:30311,57757:30316,57758:30320,57759:30322,57760:30326,57761:30328,57762:30332,57763:30336,57764:30339,57765:30344,57766:30347,57767:30350,57768:30358,57769:30355,57770:30361,57771:30362,57772:30384,57773:30388,57774:30392,57775:30393,57776:30394,57777:30402,57778:30413,57779:30422,57780:30418,57781:30430,57782:30433,57783:30437,57784:30439,57785:30442,57786:34351,57787:30459,57788:30472,57789:30471,57790:30468,57791:30505,57792:30500,57793:30494,57794:30501,57795:30502,57796:30491,57797:30519,57798:30520,57799:30535,57800:30554,57801:30568,57802:30571,57803:30555,57804:30565,57805:30591,57806:30590,57807:30585,57808:30606,57809:30603,57810:30609,57811:30624,57812:30622,57813:30640,57814:30646,57815:30649,57816:30655,57817:30652,57818:30653,57819:30651,57820:30663,57821:30669,57822:30679,57823:30682,57824:30684,57825:30691,57826:30702,57827:30716,57828:30732,57829:30738,57830:31014,57831:30752,57832:31018,57833:30789,57834:30862,57835:30836,57836:30854,57837:30844,57838:30874,57839:30860,57840:30883,57841:30901,57842:30890,57843:30895,57844:30929,57845:30918,57846:30923,57847:30932,57848:30910,57849:30908,57850:30917,57851:30922,57852:30956,57920:30951,57921:30938,57922:30973,57923:30964,57924:30983,57925:30994,57926:30993,57927:31001,57928:31020,57929:31019,57930:31040,57931:31072,57932:31063,57933:31071,57934:31066,57935:31061,57936:31059,57937:31098,57938:31103,57939:31114,57940:31133,57941:31143,57942:40779,57943:31146,57944:31150,57945:31155,57946:31161,57947:31162,57948:31177,57949:31189,57950:31207,57951:31212,57952:31201,57953:31203,57954:31240,57955:31245,57956:31256,57957:31257,57958:31264,57959:31263,57960:31104,57961:31281,57962:31291,57963:31294,57964:31287,57965:31299,57966:31319,57967:31305,57968:31329,57969:31330,57970:31337,57971:40861,57972:31344,57973:31353,57974:31357,57975:31368,57976:31383,57977:31381,57978:31384,57979:31382,57980:31401,57981:31432,57982:31408,57984:31414,57985:31429,57986:31428,57987:31423,57988:36995,57989:31431,57990:31434,57991:31437,57992:31439,57993:31445,57994:31443,57995:31449,57996:31450,57997:31453,57998:31457,57999:31458,58e3:31462,58001:31469,58002:31472,58003:31490,58004:31503,58005:31498,58006:31494,58007:31539,58008:31512,58009:31513,58010:31518,58011:31541,58012:31528,58013:31542,58014:31568,58015:31610,58016:31492,58017:31565,58018:31499,58019:31564,58020:31557,58021:31605,58022:31589,58023:31604,58024:31591,58025:31600,58026:31601,58027:31596,58028:31598,58029:31645,58030:31640,58031:31647,58032:31629,58033:31644,58034:31642,58035:31627,58036:31634,58037:31631,58038:31581,58039:31641,58040:31691,58041:31681,58042:31692,58043:31695,58044:31668,58045:31686,58046:31709,58047:31721,58048:31761,58049:31764,58050:31718,58051:31717,58052:31840,58053:31744,58054:31751,58055:31763,58056:31731,58057:31735,58058:31767,58059:31757,58060:31734,58061:31779,58062:31783,58063:31786,58064:31775,58065:31799,58066:31787,58067:31805,58068:31820,58069:31811,58070:31828,58071:31823,58072:31808,58073:31824,58074:31832,58075:31839,58076:31844,58077:31830,58078:31845,58079:31852,58080:31861,58081:31875,58082:31888,58083:31908,58084:31917,58085:31906,58086:31915,58087:31905,58088:31912,58089:31923,58090:31922,58091:31921,58092:31918,58093:31929,58094:31933,58095:31936,58096:31941,58097:31938,58098:31960,58099:31954,58100:31964,58101:31970,58102:39739,58103:31983,58104:31986,58105:31988,58106:31990,58107:31994,58108:32006,58176:32002,58177:32028,58178:32021,58179:32010,58180:32069,58181:32075,58182:32046,58183:32050,58184:32063,58185:32053,58186:32070,58187:32115,58188:32086,58189:32078,58190:32114,58191:32104,58192:32110,58193:32079,58194:32099,58195:32147,58196:32137,58197:32091,58198:32143,58199:32125,58200:32155,58201:32186,58202:32174,58203:32163,58204:32181,58205:32199,58206:32189,58207:32171,58208:32317,58209:32162,58210:32175,58211:32220,58212:32184,58213:32159,58214:32176,58215:32216,58216:32221,58217:32228,58218:32222,58219:32251,58220:32242,58221:32225,58222:32261,58223:32266,58224:32291,58225:32289,58226:32274,58227:32305,58228:32287,58229:32265,58230:32267,58231:32290,58232:32326,58233:32358,58234:32315,58235:32309,58236:32313,58237:32323,58238:32311,58240:32306,58241:32314,58242:32359,58243:32349,58244:32342,58245:32350,58246:32345,58247:32346,58248:32377,58249:32362,58250:32361,58251:32380,58252:32379,58253:32387,58254:32213,58255:32381,58256:36782,58257:32383,58258:32392,58259:32393,58260:32396,58261:32402,58262:32400,58263:32403,58264:32404,58265:32406,58266:32398,58267:32411,58268:32412,58269:32568,58270:32570,58271:32581,58272:32588,58273:32589,58274:32590,58275:32592,58276:32593,58277:32597,58278:32596,58279:32600,58280:32607,58281:32608,58282:32616,58283:32617,58284:32615,58285:32632,58286:32642,58287:32646,58288:32643,58289:32648,58290:32647,58291:32652,58292:32660,58293:32670,58294:32669,58295:32666,58296:32675,58297:32687,58298:32690,58299:32697,58300:32686,58301:32694,58302:32696,58303:35697,58304:32709,58305:32710,58306:32714,58307:32725,58308:32724,58309:32737,58310:32742,58311:32745,58312:32755,58313:32761,58314:39132,58315:32774,58316:32772,58317:32779,58318:32786,58319:32792,58320:32793,58321:32796,58322:32801,58323:32808,58324:32831,58325:32827,58326:32842,58327:32838,58328:32850,58329:32856,58330:32858,58331:32863,58332:32866,58333:32872,58334:32883,58335:32882,58336:32880,58337:32886,58338:32889,58339:32893,58340:32895,58341:32900,58342:32902,58343:32901,58344:32923,58345:32915,58346:32922,58347:32941,58348:20880,58349:32940,58350:32987,58351:32997,58352:32985,58353:32989,58354:32964,58355:32986,58356:32982,58357:33033,58358:33007,58359:33009,58360:33051,58361:33065,58362:33059,58363:33071,58364:33099,58432:38539,58433:33094,58434:33086,58435:33107,58436:33105,58437:33020,58438:33137,58439:33134,58440:33125,58441:33126,58442:33140,58443:33155,58444:33160,58445:33162,58446:33152,58447:33154,58448:33184,58449:33173,58450:33188,58451:33187,58452:33119,58453:33171,58454:33193,58455:33200,58456:33205,58457:33214,58458:33208,58459:33213,58460:33216,58461:33218,58462:33210,58463:33225,58464:33229,58465:33233,58466:33241,58467:33240,58468:33224,58469:33242,58470:33247,58471:33248,58472:33255,58473:33274,58474:33275,58475:33278,58476:33281,58477:33282,58478:33285,58479:33287,58480:33290,58481:33293,58482:33296,58483:33302,58484:33321,58485:33323,58486:33336,58487:33331,58488:33344,58489:33369,58490:33368,58491:33373,58492:33370,58493:33375,58494:33380,58496:33378,58497:33384,58498:33386,58499:33387,58500:33326,58501:33393,58502:33399,58503:33400,58504:33406,58505:33421,58506:33426,58507:33451,58508:33439,58509:33467,58510:33452,58511:33505,58512:33507,58513:33503,58514:33490,58515:33524,58516:33523,58517:33530,58518:33683,58519:33539,58520:33531,58521:33529,58522:33502,58523:33542,58524:33500,58525:33545,58526:33497,58527:33589,58528:33588,58529:33558,58530:33586,58531:33585,58532:33600,58533:33593,58534:33616,58535:33605,58536:33583,58537:33579,58538:33559,58539:33560,58540:33669,58541:33690,58542:33706,58543:33695,58544:33698,58545:33686,58546:33571,58547:33678,58548:33671,58549:33674,58550:33660,58551:33717,58552:33651,58553:33653,58554:33696,58555:33673,58556:33704,58557:33780,58558:33811,58559:33771,58560:33742,58561:33789,58562:33795,58563:33752,58564:33803,58565:33729,58566:33783,58567:33799,58568:33760,58569:33778,58570:33805,58571:33826,58572:33824,58573:33725,58574:33848,58575:34054,58576:33787,58577:33901,58578:33834,58579:33852,58580:34138,58581:33924,58582:33911,58583:33899,58584:33965,58585:33902,58586:33922,58587:33897,58588:33862,58589:33836,58590:33903,58591:33913,58592:33845,58593:33994,58594:33890,58595:33977,58596:33983,58597:33951,58598:34009,58599:33997,58600:33979,58601:34010,58602:34e3,58603:33985,58604:33990,58605:34006,58606:33953,58607:34081,58608:34047,58609:34036,58610:34071,58611:34072,58612:34092,58613:34079,58614:34069,58615:34068,58616:34044,58617:34112,58618:34147,58619:34136,58620:34120,58688:34113,58689:34306,58690:34123,58691:34133,58692:34176,58693:34212,58694:34184,58695:34193,58696:34186,58697:34216,58698:34157,58699:34196,58700:34203,58701:34282,58702:34183,58703:34204,58704:34167,58705:34174,58706:34192,58707:34249,58708:34234,58709:34255,58710:34233,58711:34256,58712:34261,58713:34269,58714:34277,58715:34268,58716:34297,58717:34314,58718:34323,58719:34315,58720:34302,58721:34298,58722:34310,58723:34338,58724:34330,58725:34352,58726:34367,58727:34381,58728:20053,58729:34388,58730:34399,58731:34407,58732:34417,58733:34451,58734:34467,58735:34473,58736:34474,58737:34443,58738:34444,58739:34486,58740:34479,58741:34500,58742:34502,58743:34480,58744:34505,58745:34851,58746:34475,58747:34516,58748:34526,58749:34537,58750:34540,58752:34527,58753:34523,58754:34543,58755:34578,58756:34566,58757:34568,58758:34560,58759:34563,58760:34555,58761:34577,58762:34569,58763:34573,58764:34553,58765:34570,58766:34612,58767:34623,58768:34615,58769:34619,58770:34597,58771:34601,58772:34586,58773:34656,58774:34655,58775:34680,58776:34636,58777:34638,58778:34676,58779:34647,58780:34664,58781:34670,58782:34649,58783:34643,58784:34659,58785:34666,58786:34821,58787:34722,58788:34719,58789:34690,58790:34735,58791:34763,58792:34749,58793:34752,58794:34768,58795:38614,58796:34731,58797:34756,58798:34739,58799:34759,58800:34758,58801:34747,58802:34799,58803:34802,58804:34784,58805:34831,58806:34829,58807:34814,58808:34806,58809:34807,58810:34830,58811:34770,58812:34833,58813:34838,58814:34837,58815:34850,58816:34849,58817:34865,58818:34870,58819:34873,58820:34855,58821:34875,58822:34884,58823:34882,58824:34898,58825:34905,58826:34910,58827:34914,58828:34923,58829:34945,58830:34942,58831:34974,58832:34933,58833:34941,58834:34997,58835:34930,58836:34946,58837:34967,58838:34962,58839:34990,58840:34969,58841:34978,58842:34957,58843:34980,58844:34992,58845:35007,58846:34993,58847:35011,58848:35012,58849:35028,58850:35032,58851:35033,58852:35037,58853:35065,58854:35074,58855:35068,58856:35060,58857:35048,58858:35058,58859:35076,58860:35084,58861:35082,58862:35091,58863:35139,58864:35102,58865:35109,58866:35114,58867:35115,58868:35137,58869:35140,58870:35131,58871:35126,58872:35128,58873:35148,58874:35101,58875:35168,58876:35166,58944:35174,58945:35172,58946:35181,58947:35178,58948:35183,58949:35188,58950:35191,58951:35198,58952:35203,58953:35208,58954:35210,58955:35219,58956:35224,58957:35233,58958:35241,58959:35238,58960:35244,58961:35247,58962:35250,58963:35258,58964:35261,58965:35263,58966:35264,58967:35290,58968:35292,58969:35293,58970:35303,58971:35316,58972:35320,58973:35331,58974:35350,58975:35344,58976:35340,58977:35355,58978:35357,58979:35365,58980:35382,58981:35393,58982:35419,58983:35410,58984:35398,58985:35400,58986:35452,58987:35437,58988:35436,58989:35426,58990:35461,58991:35458,58992:35460,58993:35496,58994:35489,58995:35473,58996:35493,58997:35494,58998:35482,58999:35491,59e3:35524,59001:35533,59002:35522,59003:35546,59004:35563,59005:35571,59006:35559,59008:35556,59009:35569,59010:35604,59011:35552,59012:35554,59013:35575,59014:35550,59015:35547,59016:35596,59017:35591,59018:35610,59019:35553,59020:35606,59021:35600,59022:35607,59023:35616,59024:35635,59025:38827,59026:35622,59027:35627,59028:35646,59029:35624,59030:35649,59031:35660,59032:35663,59033:35662,59034:35657,59035:35670,59036:35675,59037:35674,59038:35691,59039:35679,59040:35692,59041:35695,59042:35700,59043:35709,59044:35712,59045:35724,59046:35726,59047:35730,59048:35731,59049:35734,59050:35737,59051:35738,59052:35898,59053:35905,59054:35903,59055:35912,59056:35916,59057:35918,59058:35920,59059:35925,59060:35938,59061:35948,59062:35960,59063:35962,59064:35970,59065:35977,59066:35973,59067:35978,59068:35981,59069:35982,59070:35988,59071:35964,59072:35992,59073:25117,59074:36013,59075:36010,59076:36029,59077:36018,59078:36019,59079:36014,59080:36022,59081:36040,59082:36033,59083:36068,59084:36067,59085:36058,59086:36093,59087:36090,59088:36091,59089:36100,59090:36101,59091:36106,59092:36103,59093:36111,59094:36109,59095:36112,59096:40782,59097:36115,59098:36045,59099:36116,59100:36118,59101:36199,59102:36205,59103:36209,59104:36211,59105:36225,59106:36249,59107:36290,59108:36286,59109:36282,59110:36303,59111:36314,59112:36310,59113:36300,59114:36315,59115:36299,59116:36330,59117:36331,59118:36319,59119:36323,59120:36348,59121:36360,59122:36361,59123:36351,59124:36381,59125:36382,59126:36368,59127:36383,59128:36418,59129:36405,59130:36400,59131:36404,59132:36426,59200:36423,59201:36425,59202:36428,59203:36432,59204:36424,59205:36441,59206:36452,59207:36448,59208:36394,59209:36451,59210:36437,59211:36470,59212:36466,59213:36476,59214:36481,59215:36487,59216:36485,59217:36484,59218:36491,59219:36490,59220:36499,59221:36497,59222:36500,59223:36505,59224:36522,59225:36513,59226:36524,59227:36528,59228:36550,59229:36529,59230:36542,59231:36549,59232:36552,59233:36555,59234:36571,59235:36579,59236:36604,59237:36603,59238:36587,59239:36606,59240:36618,59241:36613,59242:36629,59243:36626,59244:36633,59245:36627,59246:36636,59247:36639,59248:36635,59249:36620,59250:36646,59251:36659,59252:36667,59253:36665,59254:36677,59255:36674,59256:36670,59257:36684,59258:36681,59259:36678,59260:36686,59261:36695,59262:36700,59264:36706,59265:36707,59266:36708,59267:36764,59268:36767,59269:36771,59270:36781,59271:36783,59272:36791,59273:36826,59274:36837,59275:36834,59276:36842,59277:36847,59278:36999,59279:36852,59280:36869,59281:36857,59282:36858,59283:36881,59284:36885,59285:36897,59286:36877,59287:36894,59288:36886,59289:36875,59290:36903,59291:36918,59292:36917,59293:36921,59294:36856,59295:36943,59296:36944,59297:36945,59298:36946,59299:36878,59300:36937,59301:36926,59302:36950,59303:36952,59304:36958,59305:36968,59306:36975,59307:36982,59308:38568,59309:36978,59310:36994,59311:36989,59312:36993,59313:36992,59314:37002,59315:37001,59316:37007,59317:37032,59318:37039,59319:37041,59320:37045,59321:37090,59322:37092,59323:25160,59324:37083,59325:37122,59326:37138,59327:37145,59328:37170,59329:37168,59330:37194,59331:37206,59332:37208,59333:37219,59334:37221,59335:37225,59336:37235,59337:37234,59338:37259,59339:37257,59340:37250,59341:37282,59342:37291,59343:37295,59344:37290,59345:37301,59346:37300,59347:37306,59348:37312,59349:37313,59350:37321,59351:37323,59352:37328,59353:37334,59354:37343,59355:37345,59356:37339,59357:37372,59358:37365,59359:37366,59360:37406,59361:37375,59362:37396,59363:37420,59364:37397,59365:37393,59366:37470,59367:37463,59368:37445,59369:37449,59370:37476,59371:37448,59372:37525,59373:37439,59374:37451,59375:37456,59376:37532,59377:37526,59378:37523,59379:37531,59380:37466,59381:37583,59382:37561,59383:37559,59384:37609,59385:37647,59386:37626,59387:37700,59388:37678,59456:37657,59457:37666,59458:37658,59459:37667,59460:37690,59461:37685,59462:37691,59463:37724,59464:37728,59465:37756,59466:37742,59467:37718,59468:37808,59469:37804,59470:37805,59471:37780,59472:37817,59473:37846,59474:37847,59475:37864,59476:37861,59477:37848,59478:37827,59479:37853,59480:37840,59481:37832,59482:37860,59483:37914,59484:37908,59485:37907,59486:37891,59487:37895,59488:37904,59489:37942,59490:37931,59491:37941,59492:37921,59493:37946,59494:37953,59495:37970,59496:37956,59497:37979,59498:37984,59499:37986,59500:37982,59501:37994,59502:37417,59503:38e3,59504:38005,59505:38007,59506:38013,59507:37978,59508:38012,59509:38014,59510:38017,59511:38015,59512:38274,59513:38279,59514:38282,59515:38292,59516:38294,59517:38296,59518:38297,59520:38304,59521:38312,59522:38311,59523:38317,59524:38332,59525:38331,59526:38329,59527:38334,59528:38346,59529:28662,59530:38339,59531:38349,59532:38348,59533:38357,59534:38356,59535:38358,59536:38364,59537:38369,59538:38373,59539:38370,59540:38433,59541:38440,59542:38446,59543:38447,59544:38466,59545:38476,59546:38479,59547:38475,59548:38519,59549:38492,59550:38494,59551:38493,59552:38495,59553:38502,59554:38514,59555:38508,59556:38541,59557:38552,59558:38549,59559:38551,59560:38570,59561:38567,59562:38577,59563:38578,59564:38576,59565:38580,59566:38582,59567:38584,59568:38585,59569:38606,59570:38603,59571:38601,59572:38605,59573:35149,59574:38620,59575:38669,59576:38613,59577:38649,59578:38660,59579:38662,59580:38664,59581:38675,59582:38670,59583:38673,59584:38671,59585:38678,59586:38681,59587:38692,59588:38698,59589:38704,59590:38713,59591:38717,59592:38718,59593:38724,59594:38726,59595:38728,59596:38722,59597:38729,59598:38748,59599:38752,59600:38756,59601:38758,59602:38760,59603:21202,59604:38763,59605:38769,59606:38777,59607:38789,59608:38780,59609:38785,59610:38778,59611:38790,59612:38795,59613:38799,59614:38800,59615:38812,59616:38824,59617:38822,59618:38819,59619:38835,59620:38836,59621:38851,59622:38854,59623:38856,59624:38859,59625:38876,59626:38893,59627:40783,59628:38898,59629:31455,59630:38902,59631:38901,59632:38927,59633:38924,59634:38968,59635:38948,59636:38945,59637:38967,59638:38973,59639:38982,59640:38991,59641:38987,59642:39019,59643:39023,59644:39024,59712:39025,59713:39028,59714:39027,59715:39082,59716:39087,59717:39089,59718:39094,59719:39108,59720:39107,59721:39110,59722:39145,59723:39147,59724:39171,59725:39177,59726:39186,59727:39188,59728:39192,59729:39201,59730:39197,59731:39198,59732:39204,59733:39200,59734:39212,59735:39214,59736:39229,59737:39230,59738:39234,59739:39241,59740:39237,59741:39248,59742:39243,59743:39249,59744:39250,59745:39244,59746:39253,59747:39319,59748:39320,59749:39333,59750:39341,59751:39342,59752:39356,59753:39391,59754:39387,59755:39389,59756:39384,59757:39377,59758:39405,59759:39406,59760:39409,59761:39410,59762:39419,59763:39416,59764:39425,59765:39439,59766:39429,59767:39394,59768:39449,59769:39467,59770:39479,59771:39493,59772:39490,59773:39488,59774:39491,59776:39486,59777:39509,59778:39501,59779:39515,59780:39511,59781:39519,59782:39522,59783:39525,59784:39524,59785:39529,59786:39531,59787:39530,59788:39597,59789:39600,59790:39612,59791:39616,59792:39631,59793:39633,59794:39635,59795:39636,59796:39646,59797:39647,59798:39650,59799:39651,59800:39654,59801:39663,59802:39659,59803:39662,59804:39668,59805:39665,59806:39671,59807:39675,59808:39686,59809:39704,59810:39706,59811:39711,59812:39714,59813:39715,59814:39717,59815:39719,59816:39720,59817:39721,59818:39722,59819:39726,59820:39727,59821:39730,59822:39748,59823:39747,59824:39759,59825:39757,59826:39758,59827:39761,59828:39768,59829:39796,59830:39827,59831:39811,59832:39825,59833:39830,59834:39831,59835:39839,59836:39840,59837:39848,59838:39860,59839:39872,59840:39882,59841:39865,59842:39878,59843:39887,59844:39889,59845:39890,59846:39907,59847:39906,59848:39908,59849:39892,59850:39905,59851:39994,59852:39922,59853:39921,59854:39920,59855:39957,59856:39956,59857:39945,59858:39955,59859:39948,59860:39942,59861:39944,59862:39954,59863:39946,59864:39940,59865:39982,59866:39963,59867:39973,59868:39972,59869:39969,59870:39984,59871:40007,59872:39986,59873:40006,59874:39998,59875:40026,59876:40032,59877:40039,59878:40054,59879:40056,59880:40167,59881:40172,59882:40176,59883:40201,59884:40200,59885:40171,59886:40195,59887:40198,59888:40234,59889:40230,59890:40367,59891:40227,59892:40223,59893:40260,59894:40213,59895:40210,59896:40257,59897:40255,59898:40254,59899:40262,59900:40264,59968:40285,59969:40286,59970:40292,59971:40273,59972:40272,59973:40281,59974:40306,59975:40329,59976:40327,59977:40363,59978:40303,59979:40314,59980:40346,59981:40356,59982:40361,59983:40370,59984:40388,59985:40385,59986:40379,59987:40376,59988:40378,59989:40390,59990:40399,59991:40386,59992:40409,59993:40403,59994:40440,59995:40422,59996:40429,59997:40431,59998:40445,59999:40474,6e4:40475,60001:40478,60002:40565,60003:40569,60004:40573,60005:40577,60006:40584,60007:40587,60008:40588,60009:40594,60010:40597,60011:40593,60012:40605,60013:40613,60014:40617,60015:40632,60016:40618,60017:40621,60018:38753,60019:40652,60020:40654,60021:40655,60022:40656,60023:40660,60024:40668,60025:40670,60026:40669,60027:40672,60028:40677,60029:40680,60030:40687,60032:40692,60033:40694,60034:40695,60035:40697,60036:40699,60037:40700,60038:40701,60039:40711,60040:40712,60041:30391,60042:40725,60043:40737,60044:40748,60045:40766,60046:40778,60047:40786,60048:40788,60049:40803,60050:40799,60051:40800,60052:40801,60053:40806,60054:40807,60055:40812,60056:40810,60057:40823,60058:40818,60059:40822,60060:40853,60061:40860,60062:40864,60063:22575,60064:27079,60065:36953,60066:29796,60067:20956,60068:29081}},function(o,e,r){"use strict";Object.defineProperty(e,"__esModule",{value:!0});var t=r(1),c=r(2);e.decode=function(o,e){var r=new Uint8ClampedArray(o.length);r.set(o);for(var s=new t.default(285,256,0),a=new c.default(s,r),n=new Uint8ClampedArray(e),d=!1,l=0;l<e;l++){var i=a.evaluateAt(s.exp(l+s.generatorBase));n[n.length-1-l]=i,0!==i&&(d=!0)}if(!d)return r;var B=new c.default(s,n),k=function(o,e,r,t){var c;e.degree()<r.degree()&&(e=(c=[r,e])[0],r=c[1]);for(var s=e,a=r,n=o.zero,d=o.one;a.degree()>=t/2;){var l=s,i=n;if(n=d,(s=a).isZero())return null;a=l;for(var B=o.zero,k=s.getCoefficient(s.degree()),u=o.inverse(k);a.degree()>=s.degree()&&!a.isZero();){var C=a.degree()-s.degree(),m=o.multiply(a.getCoefficient(a.degree()),u);B=B.addOrSubtract(o.buildMonomial(C,m)),a=a.addOrSubtract(s.multiplyByMonomial(C,m))}if(d=B.multiplyPoly(n).addOrSubtract(i),a.degree()>=s.degree())return null}var f=d.getCoefficient(0);if(0===f)return null;var w=o.inverse(f);return[d.multiply(w),a.multiply(w)]}(s,s.buildMonomial(e,1),B,e);if(null===k)return null;var u=function(o,e){var r=e.degree();if(1===r)return[e.getCoefficient(1)];for(var t=new Array(r),c=0,s=1;s<o.size&&c<r;s++)0===e.evaluateAt(s)&&(t[c]=o.inverse(s),c++);return c!==r?null:t}(s,k[0]);if(null==u)return null;for(var C=function(o,e,r){for(var c=r.length,s=new Array(c),a=0;a<c;a++){for(var n=o.inverse(r[a]),d=1,l=0;l<c;l++)a!==l&&(d=o.multiply(d,t.addOrSubtractGF(1,o.multiply(r[l],n))));s[a]=o.multiply(e.evaluateAt(n),o.inverse(d)),0!==o.generatorBase&&(s[a]=o.multiply(s[a],n))}return s}(s,k[1],u),m=0;m<u.length;m++){var f=r.length-1-s.log(u[m]);if(f<0)return null;r[f]=t.addOrSubtractGF(r[f],C[m])}return r}},function(o,e,r){"use strict";Object.defineProperty(e,"__esModule",{value:!0}),e.VERSIONS=[{infoBits:null,versionNumber:1,alignmentPatternCenters:[],errorCorrectionLevels:[{ecCodewordsPerBlock:7,ecBlocks:[{numBlocks:1,dataCodewordsPerBlock:19}]},{ecCodewordsPerBlock:10,ecBlocks:[{numBlocks:1,dataCodewordsPerBlock:16}]},{ecCodewordsPerBlock:13,ecBlocks:[{numBlocks:1,dataCodewordsPerBlock:13}]},{ecCodewordsPerBlock:17,ecBlocks:[{numBlocks:1,dataCodewordsPerBlock:9}]}]},{infoBits:null,versionNumber:2,alignmentPatternCenters:[6,18],errorCorrectionLevels:[{ecCodewordsPerBlock:10,ecBlocks:[{numBlocks:1,dataCodewordsPerBlock:34}]},{ecCodewordsPerBlock:16,ecBlocks:[{numBlocks:1,dataCodewordsPerBlock:28}]},{ecCodewordsPerBlock:22,ecBlocks:[{numBlocks:1,dataCodewordsPerBlock:22}]},{ecCodewordsPerBlock:28,ecBlocks:[{numBlocks:1,dataCodewordsPerBlock:16}]}]},{infoBits:null,versionNumber:3,alignmentPatternCenters:[6,22],errorCorrectionLevels:[{ecCodewordsPerBlock:15,ecBlocks:[{numBlocks:1,dataCodewordsPerBlock:55}]},{ecCodewordsPerBlock:26,ecBlocks:[{numBlocks:1,dataCodewordsPerBlock:44}]},{ecCodewordsPerBlock:18,ecBlocks:[{numBlocks:2,dataCodewordsPerBlock:17}]},{ecCodewordsPerBlock:22,ecBlocks:[{numBlocks:2,dataCodewordsPerBlock:13}]}]},{infoBits:null,versionNumber:4,alignmentPatternCenters:[6,26],errorCorrectionLevels:[{ecCodewordsPerBlock:20,ecBlocks:[{numBlocks:1,dataCodewordsPerBlock:80}]},{ecCodewordsPerBlock:18,ecBlocks:[{numBlocks:2,dataCodewordsPerBlock:32}]},{ecCodewordsPerBlock:26,ecBlocks:[{numBlocks:2,dataCodewordsPerBlock:24}]},{ecCodewordsPerBlock:16,ecBlocks:[{numBlocks:4,dataCodewordsPerBlock:9}]}]},{infoBits:null,versionNumber:5,alignmentPatternCenters:[6,30],errorCorrectionLevels:[{ecCodewordsPerBlock:26,ecBlocks:[{numBlocks:1,dataCodewordsPerBlock:108}]},{ecCodewordsPerBlock:24,ecBlocks:[{numBlocks:2,dataCodewordsPerBlock:43}]},{ecCodewordsPerBlock:18,ecBlocks:[{numBlocks:2,dataCodewordsPerBlock:15},{numBlocks:2,dataCodewordsPerBlock:16}]},{ecCodewordsPerBlock:22,ecBlocks:[{numBlocks:2,dataCodewordsPerBlock:11},{numBlocks:2,dataCodewordsPerBlock:12}]}]},{infoBits:null,versionNumber:6,alignmentPatternCenters:[6,34],errorCorrectionLevels:[{ecCodewordsPerBlock:18,ecBlocks:[{numBlocks:2,dataCodewordsPerBlock:68}]},{ecCodewordsPerBlock:16,ecBlocks:[{numBlocks:4,dataCodewordsPerBlock:27}]},{ecCodewordsPerBlock:24,ecBlocks:[{numBlocks:4,dataCodewordsPerBlock:19}]},{ecCodewordsPerBlock:28,ecBlocks:[{numBlocks:4,dataCodewordsPerBlock:15}]}]},{infoBits:31892,versionNumber:7,alignmentPatternCenters:[6,22,38],errorCorrectionLevels:[{ecCodewordsPerBlock:20,ecBlocks:[{numBlocks:2,dataCodewordsPerBlock:78}]},{ecCodewordsPerBlock:18,ecBlocks:[{numBlocks:4,dataCodewordsPerBlock:31}]},{ecCodewordsPerBlock:18,ecBlocks:[{numBlocks:2,dataCodewordsPerBlock:14},{numBlocks:4,dataCodewordsPerBlock:15}]},{ecCodewordsPerBlock:26,ecBlocks:[{numBlocks:4,dataCodewordsPerBlock:13},{numBlocks:1,dataCodewordsPerBlock:14}]}]},{infoBits:34236,versionNumber:8,alignmentPatternCenters:[6,24,42],errorCorrectionLevels:[{ecCodewordsPerBlock:24,ecBlocks:[{numBlocks:2,dataCodewordsPerBlock:97}]},{ecCodewordsPerBlock:22,ecBlocks:[{numBlocks:2,dataCodewordsPerBlock:38},{numBlocks:2,dataCodewordsPerBlock:39}]},{ecCodewordsPerBlock:22,ecBlocks:[{numBlocks:4,dataCodewordsPerBlock:18},{numBlocks:2,dataCodewordsPerBlock:19}]},{ecCodewordsPerBlock:26,ecBlocks:[{numBlocks:4,dataCodewordsPerBlock:14},{numBlocks:2,dataCodewordsPerBlock:15}]}]},{infoBits:39577,versionNumber:9,alignmentPatternCenters:[6,26,46],errorCorrectionLevels:[{ecCodewordsPerBlock:30,ecBlocks:[{numBlocks:2,dataCodewordsPerBlock:116}]},{ecCodewordsPerBlock:22,ecBlocks:[{numBlocks:3,dataCodewordsPerBlock:36},{numBlocks:2,dataCodewordsPerBlock:37}]},{ecCodewordsPerBlock:20,ecBlocks:[{numBlocks:4,dataCodewordsPerBlock:16},{numBlocks:4,dataCodewordsPerBlock:17}]},{ecCodewordsPerBlock:24,ecBlocks:[{numBlocks:4,dataCodewordsPerBlock:12},{numBlocks:4,dataCodewordsPerBlock:13}]}]},{infoBits:42195,versionNumber:10,alignmentPatternCenters:[6,28,50],errorCorrectionLevels:[{ecCodewordsPerBlock:18,ecBlocks:[{numBlocks:2,dataCodewordsPerBlock:68},{numBlocks:2,dataCodewordsPerBlock:69}]},{ecCodewordsPerBlock:26,ecBlocks:[{numBlocks:4,dataCodewordsPerBlock:43},{numBlocks:1,dataCodewordsPerBlock:44}]},{ecCodewordsPerBlock:24,ecBlocks:[{numBlocks:6,dataCodewordsPerBlock:19},{numBlocks:2,dataCodewordsPerBlock:20}]},{ecCodewordsPerBlock:28,ecBlocks:[{numBlocks:6,dataCodewordsPerBlock:15},{numBlocks:2,dataCodewordsPerBlock:16}]}]},{infoBits:48118,versionNumber:11,alignmentPatternCenters:[6,30,54],errorCorrectionLevels:[{ecCodewordsPerBlock:20,ecBlocks:[{numBlocks:4,dataCodewordsPerBlock:81}]},{ecCodewordsPerBlock:30,ecBlocks:[{numBlocks:1,dataCodewordsPerBlock:50},{numBlocks:4,dataCodewordsPerBlock:51}]},{ecCodewordsPerBlock:28,ecBlocks:[{numBlocks:4,dataCodewordsPerBlock:22},{numBlocks:4,dataCodewordsPerBlock:23}]},{ecCodewordsPerBlock:24,ecBlocks:[{numBlocks:3,dataCodewordsPerBlock:12},{numBlocks:8,dataCodewordsPerBlock:13}]}]},{infoBits:51042,versionNumber:12,alignmentPatternCenters:[6,32,58],errorCorrectionLevels:[{ecCodewordsPerBlock:24,ecBlocks:[{numBlocks:2,dataCodewordsPerBlock:92},{numBlocks:2,dataCodewordsPerBlock:93}]},{ecCodewordsPerBlock:22,ecBlocks:[{numBlocks:6,dataCodewordsPerBlock:36},{numBlocks:2,dataCodewordsPerBlock:37}]},{ecCodewordsPerBlock:26,ecBlocks:[{numBlocks:4,dataCodewordsPerBlock:20},{numBlocks:6,dataCodewordsPerBlock:21}]},{ecCodewordsPerBlock:28,ecBlocks:[{numBlocks:7,dataCodewordsPerBlock:14},{numBlocks:4,dataCodewordsPerBlock:15}]}]},{infoBits:55367,versionNumber:13,alignmentPatternCenters:[6,34,62],errorCorrectionLevels:[{ecCodewordsPerBlock:26,ecBlocks:[{numBlocks:4,dataCodewordsPerBlock:107}]},{ecCodewordsPerBlock:22,ecBlocks:[{numBlocks:8,dataCodewordsPerBlock:37},{numBlocks:1,dataCodewordsPerBlock:38}]},{ecCodewordsPerBlock:24,ecBlocks:[{numBlocks:8,dataCodewordsPerBlock:20},{numBlocks:4,dataCodewordsPerBlock:21}]},{ecCodewordsPerBlock:22,ecBlocks:[{numBlocks:12,dataCodewordsPerBlock:11},{numBlocks:4,dataCodewordsPerBlock:12}]}]},{infoBits:58893,versionNumber:14,alignmentPatternCenters:[6,26,46,66],errorCorrectionLevels:[{ecCodewordsPerBlock:30,ecBlocks:[{numBlocks:3,dataCodewordsPerBlock:115},{numBlocks:1,dataCodewordsPerBlock:116}]},{ecCodewordsPerBlock:24,ecBlocks:[{numBlocks:4,dataCodewordsPerBlock:40},{numBlocks:5,dataCodewordsPerBlock:41}]},{ecCodewordsPerBlock:20,ecBlocks:[{numBlocks:11,dataCodewordsPerBlock:16},{numBlocks:5,dataCodewordsPerBlock:17}]},{ecCodewordsPerBlock:24,ecBlocks:[{numBlocks:11,dataCodewordsPerBlock:12},{numBlocks:5,dataCodewordsPerBlock:13}]}]},{infoBits:63784,versionNumber:15,alignmentPatternCenters:[6,26,48,70],errorCorrectionLevels:[{ecCodewordsPerBlock:22,ecBlocks:[{numBlocks:5,dataCodewordsPerBlock:87},{numBlocks:1,dataCodewordsPerBlock:88}]},{ecCodewordsPerBlock:24,ecBlocks:[{numBlocks:5,dataCodewordsPerBlock:41},{numBlocks:5,dataCodewordsPerBlock:42}]},{ecCodewordsPerBlock:30,ecBlocks:[{numBlocks:5,dataCodewordsPerBlock:24},{numBlocks:7,dataCodewordsPerBlock:25}]},{ecCodewordsPerBlock:24,ecBlocks:[{numBlocks:11,dataCodewordsPerBlock:12},{numBlocks:7,dataCodewordsPerBlock:13}]}]},{infoBits:68472,versionNumber:16,alignmentPatternCenters:[6,26,50,74],errorCorrectionLevels:[{ecCodewordsPerBlock:24,ecBlocks:[{numBlocks:5,dataCodewordsPerBlock:98},{numBlocks:1,dataCodewordsPerBlock:99}]},{ecCodewordsPerBlock:28,ecBlocks:[{numBlocks:7,dataCodewordsPerBlock:45},{numBlocks:3,dataCodewordsPerBlock:46}]},{ecCodewordsPerBlock:24,ecBlocks:[{numBlocks:15,dataCodewordsPerBlock:19},{numBlocks:2,dataCodewordsPerBlock:20}]},{ecCodewordsPerBlock:30,ecBlocks:[{numBlocks:3,dataCodewordsPerBlock:15},{numBlocks:13,dataCodewordsPerBlock:16}]}]},{infoBits:70749,versionNumber:17,alignmentPatternCenters:[6,30,54,78],errorCorrectionLevels:[{ecCodewordsPerBlock:28,ecBlocks:[{numBlocks:1,dataCodewordsPerBlock:107},{numBlocks:5,dataCodewordsPerBlock:108}]},{ecCodewordsPerBlock:28,ecBlocks:[{numBlocks:10,dataCodewordsPerBlock:46},{numBlocks:1,dataCodewordsPerBlock:47}]},{ecCodewordsPerBlock:28,ecBlocks:[{numBlocks:1,dataCodewordsPerBlock:22},{numBlocks:15,dataCodewordsPerBlock:23}]},{ecCodewordsPerBlock:28,ecBlocks:[{numBlocks:2,dataCodewordsPerBlock:14},{numBlocks:17,dataCodewordsPerBlock:15}]}]},{infoBits:76311,versionNumber:18,alignmentPatternCenters:[6,30,56,82],errorCorrectionLevels:[{ecCodewordsPerBlock:30,ecBlocks:[{numBlocks:5,dataCodewordsPerBlock:120},{numBlocks:1,dataCodewordsPerBlock:121}]},{ecCodewordsPerBlock:26,ecBlocks:[{numBlocks:9,dataCodewordsPerBlock:43},{numBlocks:4,dataCodewordsPerBlock:44}]},{ecCodewordsPerBlock:28,ecBlocks:[{numBlocks:17,dataCodewordsPerBlock:22},{numBlocks:1,dataCodewordsPerBlock:23}]},{ecCodewordsPerBlock:28,ecBlocks:[{numBlocks:2,dataCodewordsPerBlock:14},{numBlocks:19,dataCodewordsPerBlock:15}]}]},{infoBits:79154,versionNumber:19,alignmentPatternCenters:[6,30,58,86],errorCorrectionLevels:[{ecCodewordsPerBlock:28,ecBlocks:[{numBlocks:3,dataCodewordsPerBlock:113},{numBlocks:4,dataCodewordsPerBlock:114}]},{ecCodewordsPerBlock:26,ecBlocks:[{numBlocks:3,dataCodewordsPerBlock:44},{numBlocks:11,dataCodewordsPerBlock:45}]},{ecCodewordsPerBlock:26,ecBlocks:[{numBlocks:17,dataCodewordsPerBlock:21},{numBlocks:4,dataCodewordsPerBlock:22}]},{ecCodewordsPerBlock:26,ecBlocks:[{numBlocks:9,dataCodewordsPerBlock:13},{numBlocks:16,dataCodewordsPerBlock:14}]}]},{infoBits:84390,versionNumber:20,alignmentPatternCenters:[6,34,62,90],errorCorrectionLevels:[{ecCodewordsPerBlock:28,ecBlocks:[{numBlocks:3,dataCodewordsPerBlock:107},{numBlocks:5,dataCodewordsPerBlock:108}]},{ecCodewordsPerBlock:26,ecBlocks:[{numBlocks:3,dataCodewordsPerBlock:41},{numBlocks:13,dataCodewordsPerBlock:42}]},{ecCodewordsPerBlock:30,ecBlocks:[{numBlocks:15,dataCodewordsPerBlock:24},{numBlocks:5,dataCodewordsPerBlock:25}]},{ecCodewordsPerBlock:28,ecBlocks:[{numBlocks:15,dataCodewordsPerBlock:15},{numBlocks:10,dataCodewordsPerBlock:16}]}]},{infoBits:87683,versionNumber:21,alignmentPatternCenters:[6,28,50,72,94],errorCorrectionLevels:[{ecCodewordsPerBlock:28,ecBlocks:[{numBlocks:4,dataCodewordsPerBlock:116},{numBlocks:4,dataCodewordsPerBlock:117}]},{ecCodewordsPerBlock:26,ecBlocks:[{numBlocks:17,dataCodewordsPerBlock:42}]},{ecCodewordsPerBlock:28,ecBlocks:[{numBlocks:17,dataCodewordsPerBlock:22},{numBlocks:6,dataCodewordsPerBlock:23}]},{ecCodewordsPerBlock:30,ecBlocks:[{numBlocks:19,dataCodewordsPerBlock:16},{numBlocks:6,dataCodewordsPerBlock:17}]}]},{infoBits:92361,versionNumber:22,alignmentPatternCenters:[6,26,50,74,98],errorCorrectionLevels:[{ecCodewordsPerBlock:28,ecBlocks:[{numBlocks:2,dataCodewordsPerBlock:111},{numBlocks:7,dataCodewordsPerBlock:112}]},{ecCodewordsPerBlock:28,ecBlocks:[{numBlocks:17,dataCodewordsPerBlock:46}]},{ecCodewordsPerBlock:30,ecBlocks:[{numBlocks:7,dataCodewordsPerBlock:24},{numBlocks:16,dataCodewordsPerBlock:25}]},{ecCodewordsPerBlock:24,ecBlocks:[{numBlocks:34,dataCodewordsPerBlock:13}]}]},{infoBits:96236,versionNumber:23,alignmentPatternCenters:[6,30,54,74,102],errorCorrectionLevels:[{ecCodewordsPerBlock:30,ecBlocks:[{numBlocks:4,dataCodewordsPerBlock:121},{numBlocks:5,dataCodewordsPerBlock:122}]},{ecCodewordsPerBlock:28,ecBlocks:[{numBlocks:4,dataCodewordsPerBlock:47},{numBlocks:14,dataCodewordsPerBlock:48}]},{ecCodewordsPerBlock:30,ecBlocks:[{numBlocks:11,dataCodewordsPerBlock:24},{numBlocks:14,dataCodewordsPerBlock:25}]},{ecCodewordsPerBlock:30,ecBlocks:[{numBlocks:16,dataCodewordsPerBlock:15},{numBlocks:14,dataCodewordsPerBlock:16}]}]},{infoBits:102084,versionNumber:24,alignmentPatternCenters:[6,28,54,80,106],errorCorrectionLevels:[{ecCodewordsPerBlock:30,ecBlocks:[{numBlocks:6,dataCodewordsPerBlock:117},{numBlocks:4,dataCodewordsPerBlock:118}]},{ecCodewordsPerBlock:28,ecBlocks:[{numBlocks:6,dataCodewordsPerBlock:45},{numBlocks:14,dataCodewordsPerBlock:46}]},{ecCodewordsPerBlock:30,ecBlocks:[{numBlocks:11,dataCodewordsPerBlock:24},{numBlocks:16,dataCodewordsPerBlock:25}]},{ecCodewordsPerBlock:30,ecBlocks:[{numBlocks:30,dataCodewordsPerBlock:16},{numBlocks:2,dataCodewordsPerBlock:17}]}]},{infoBits:102881,versionNumber:25,alignmentPatternCenters:[6,32,58,84,110],errorCorrectionLevels:[{ecCodewordsPerBlock:26,ecBlocks:[{numBlocks:8,dataCodewordsPerBlock:106},{numBlocks:4,dataCodewordsPerBlock:107}]},{ecCodewordsPerBlock:28,ecBlocks:[{numBlocks:8,dataCodewordsPerBlock:47},{numBlocks:13,dataCodewordsPerBlock:48}]},{ecCodewordsPerBlock:30,ecBlocks:[{numBlocks:7,dataCodewordsPerBlock:24},{numBlocks:22,dataCodewordsPerBlock:25}]},{ecCodewordsPerBlock:30,ecBlocks:[{numBlocks:22,dataCodewordsPerBlock:15},{numBlocks:13,dataCodewordsPerBlock:16}]}]},{infoBits:110507,versionNumber:26,alignmentPatternCenters:[6,30,58,86,114],errorCorrectionLevels:[{ecCodewordsPerBlock:28,ecBlocks:[{numBlocks:10,dataCodewordsPerBlock:114},{numBlocks:2,dataCodewordsPerBlock:115}]},{ecCodewordsPerBlock:28,ecBlocks:[{numBlocks:19,dataCodewordsPerBlock:46},{numBlocks:4,dataCodewordsPerBlock:47}]},{ecCodewordsPerBlock:28,ecBlocks:[{numBlocks:28,dataCodewordsPerBlock:22},{numBlocks:6,dataCodewordsPerBlock:23}]},{ecCodewordsPerBlock:30,ecBlocks:[{numBlocks:33,dataCodewordsPerBlock:16},{numBlocks:4,dataCodewordsPerBlock:17}]}]},{infoBits:110734,versionNumber:27,alignmentPatternCenters:[6,34,62,90,118],errorCorrectionLevels:[{ecCodewordsPerBlock:30,ecBlocks:[{numBlocks:8,dataCodewordsPerBlock:122},{numBlocks:4,dataCodewordsPerBlock:123}]},{ecCodewordsPerBlock:28,ecBlocks:[{numBlocks:22,dataCodewordsPerBlock:45},{numBlocks:3,dataCodewordsPerBlock:46}]},{ecCodewordsPerBlock:30,ecBlocks:[{numBlocks:8,dataCodewordsPerBlock:23},{numBlocks:26,dataCodewordsPerBlock:24}]},{ecCodewordsPerBlock:30,ecBlocks:[{numBlocks:12,dataCodewordsPerBlock:15},{numBlocks:28,dataCodewordsPerBlock:16}]}]},{infoBits:117786,versionNumber:28,alignmentPatternCenters:[6,26,50,74,98,122],errorCorrectionLevels:[{ecCodewordsPerBlock:30,ecBlocks:[{numBlocks:3,dataCodewordsPerBlock:117},{numBlocks:10,dataCodewordsPerBlock:118}]},{ecCodewordsPerBlock:28,ecBlocks:[{numBlocks:3,dataCodewordsPerBlock:45},{numBlocks:23,dataCodewordsPerBlock:46}]},{ecCodewordsPerBlock:30,ecBlocks:[{numBlocks:4,dataCodewordsPerBlock:24},{numBlocks:31,dataCodewordsPerBlock:25}]},{ecCodewordsPerBlock:30,ecBlocks:[{numBlocks:11,dataCodewordsPerBlock:15},{numBlocks:31,dataCodewordsPerBlock:16}]}]},{infoBits:119615,versionNumber:29,alignmentPatternCenters:[6,30,54,78,102,126],errorCorrectionLevels:[{ecCodewordsPerBlock:30,ecBlocks:[{numBlocks:7,dataCodewordsPerBlock:116},{numBlocks:7,dataCodewordsPerBlock:117}]},{ecCodewordsPerBlock:28,ecBlocks:[{numBlocks:21,dataCodewordsPerBlock:45},{numBlocks:7,dataCodewordsPerBlock:46}]},{ecCodewordsPerBlock:30,ecBlocks:[{numBlocks:1,dataCodewordsPerBlock:23},{numBlocks:37,dataCodewordsPerBlock:24}]},{ecCodewordsPerBlock:30,ecBlocks:[{numBlocks:19,dataCodewordsPerBlock:15},{numBlocks:26,dataCodewordsPerBlock:16}]}]},{infoBits:126325,versionNumber:30,alignmentPatternCenters:[6,26,52,78,104,130],errorCorrectionLevels:[{ecCodewordsPerBlock:30,ecBlocks:[{numBlocks:5,dataCodewordsPerBlock:115},{numBlocks:10,dataCodewordsPerBlock:116}]},{ecCodewordsPerBlock:28,ecBlocks:[{numBlocks:19,dataCodewordsPerBlock:47},{numBlocks:10,dataCodewordsPerBlock:48}]},{ecCodewordsPerBlock:30,ecBlocks:[{numBlocks:15,dataCodewordsPerBlock:24},{numBlocks:25,dataCodewordsPerBlock:25}]},{ecCodewordsPerBlock:30,ecBlocks:[{numBlocks:23,dataCodewordsPerBlock:15},{numBlocks:25,dataCodewordsPerBlock:16}]}]},{infoBits:127568,versionNumber:31,alignmentPatternCenters:[6,30,56,82,108,134],errorCorrectionLevels:[{ecCodewordsPerBlock:30,ecBlocks:[{numBlocks:13,dataCodewordsPerBlock:115},{numBlocks:3,dataCodewordsPerBlock:116}]},{ecCodewordsPerBlock:28,ecBlocks:[{numBlocks:2,dataCodewordsPerBlock:46},{numBlocks:29,dataCodewordsPerBlock:47}]},{ecCodewordsPerBlock:30,ecBlocks:[{numBlocks:42,dataCodewordsPerBlock:24},{numBlocks:1,dataCodewordsPerBlock:25}]},{ecCodewordsPerBlock:30,ecBlocks:[{numBlocks:23,dataCodewordsPerBlock:15},{numBlocks:28,dataCodewordsPerBlock:16}]}]},{infoBits:133589,versionNumber:32,alignmentPatternCenters:[6,34,60,86,112,138],errorCorrectionLevels:[{ecCodewordsPerBlock:30,ecBlocks:[{numBlocks:17,dataCodewordsPerBlock:115}]},{ecCodewordsPerBlock:28,ecBlocks:[{numBlocks:10,dataCodewordsPerBlock:46},{numBlocks:23,dataCodewordsPerBlock:47}]},{ecCodewordsPerBlock:30,ecBlocks:[{numBlocks:10,dataCodewordsPerBlock:24},{numBlocks:35,dataCodewordsPerBlock:25}]},{ecCodewordsPerBlock:30,ecBlocks:[{numBlocks:19,dataCodewordsPerBlock:15},{numBlocks:35,dataCodewordsPerBlock:16}]}]},{infoBits:136944,versionNumber:33,alignmentPatternCenters:[6,30,58,86,114,142],errorCorrectionLevels:[{ecCodewordsPerBlock:30,ecBlocks:[{numBlocks:17,dataCodewordsPerBlock:115},{numBlocks:1,dataCodewordsPerBlock:116}]},{ecCodewordsPerBlock:28,ecBlocks:[{numBlocks:14,dataCodewordsPerBlock:46},{numBlocks:21,dataCodewordsPerBlock:47}]},{ecCodewordsPerBlock:30,ecBlocks:[{numBlocks:29,dataCodewordsPerBlock:24},{numBlocks:19,dataCodewordsPerBlock:25}]},{ecCodewordsPerBlock:30,ecBlocks:[{numBlocks:11,dataCodewordsPerBlock:15},{numBlocks:46,dataCodewordsPerBlock:16}]}]},{infoBits:141498,versionNumber:34,alignmentPatternCenters:[6,34,62,90,118,146],errorCorrectionLevels:[{ecCodewordsPerBlock:30,ecBlocks:[{numBlocks:13,dataCodewordsPerBlock:115},{numBlocks:6,dataCodewordsPerBlock:116}]},{ecCodewordsPerBlock:28,ecBlocks:[{numBlocks:14,dataCodewordsPerBlock:46},{numBlocks:23,dataCodewordsPerBlock:47}]},{ecCodewordsPerBlock:30,ecBlocks:[{numBlocks:44,dataCodewordsPerBlock:24},{numBlocks:7,dataCodewordsPerBlock:25}]},{ecCodewordsPerBlock:30,ecBlocks:[{numBlocks:59,dataCodewordsPerBlock:16},{numBlocks:1,dataCodewordsPerBlock:17}]}]},{infoBits:145311,versionNumber:35,alignmentPatternCenters:[6,30,54,78,102,126,150],errorCorrectionLevels:[{ecCodewordsPerBlock:30,ecBlocks:[{numBlocks:12,dataCodewordsPerBlock:121},{numBlocks:7,dataCodewordsPerBlock:122}]},{ecCodewordsPerBlock:28,ecBlocks:[{numBlocks:12,dataCodewordsPerBlock:47},{numBlocks:26,dataCodewordsPerBlock:48}]},{ecCodewordsPerBlock:30,ecBlocks:[{numBlocks:39,dataCodewordsPerBlock:24},{numBlocks:14,dataCodewordsPerBlock:25}]},{ecCodewordsPerBlock:30,ecBlocks:[{numBlocks:22,dataCodewordsPerBlock:15},{numBlocks:41,dataCodewordsPerBlock:16}]}]},{infoBits:150283,versionNumber:36,alignmentPatternCenters:[6,24,50,76,102,128,154],errorCorrectionLevels:[{ecCodewordsPerBlock:30,ecBlocks:[{numBlocks:6,dataCodewordsPerBlock:121},{numBlocks:14,dataCodewordsPerBlock:122}]},{ecCodewordsPerBlock:28,ecBlocks:[{numBlocks:6,dataCodewordsPerBlock:47},{numBlocks:34,dataCodewordsPerBlock:48}]},{ecCodewordsPerBlock:30,ecBlocks:[{numBlocks:46,dataCodewordsPerBlock:24},{numBlocks:10,dataCodewordsPerBlock:25}]},{ecCodewordsPerBlock:30,ecBlocks:[{numBlocks:2,dataCodewordsPerBlock:15},{numBlocks:64,dataCodewordsPerBlock:16}]}]},{infoBits:152622,versionNumber:37,alignmentPatternCenters:[6,28,54,80,106,132,158],errorCorrectionLevels:[{ecCodewordsPerBlock:30,ecBlocks:[{numBlocks:17,dataCodewordsPerBlock:122},{numBlocks:4,dataCodewordsPerBlock:123}]},{ecCodewordsPerBlock:28,ecBlocks:[{numBlocks:29,dataCodewordsPerBlock:46},{numBlocks:14,dataCodewordsPerBlock:47}]},{ecCodewordsPerBlock:30,ecBlocks:[{numBlocks:49,dataCodewordsPerBlock:24},{numBlocks:10,dataCodewordsPerBlock:25}]},{ecCodewordsPerBlock:30,ecBlocks:[{numBlocks:24,dataCodewordsPerBlock:15},{numBlocks:46,dataCodewordsPerBlock:16}]}]},{infoBits:158308,versionNumber:38,alignmentPatternCenters:[6,32,58,84,110,136,162],errorCorrectionLevels:[{ecCodewordsPerBlock:30,ecBlocks:[{numBlocks:4,dataCodewordsPerBlock:122},{numBlocks:18,dataCodewordsPerBlock:123}]},{ecCodewordsPerBlock:28,ecBlocks:[{numBlocks:13,dataCodewordsPerBlock:46},{numBlocks:32,dataCodewordsPerBlock:47}]},{ecCodewordsPerBlock:30,ecBlocks:[{numBlocks:48,dataCodewordsPerBlock:24},{numBlocks:14,dataCodewordsPerBlock:25}]},{ecCodewordsPerBlock:30,ecBlocks:[{numBlocks:42,dataCodewordsPerBlock:15},{numBlocks:32,dataCodewordsPerBlock:16}]}]},{infoBits:161089,versionNumber:39,alignmentPatternCenters:[6,26,54,82,110,138,166],errorCorrectionLevels:[{ecCodewordsPerBlock:30,ecBlocks:[{numBlocks:20,dataCodewordsPerBlock:117},{numBlocks:4,dataCodewordsPerBlock:118}]},{ecCodewordsPerBlock:28,ecBlocks:[{numBlocks:40,dataCodewordsPerBlock:47},{numBlocks:7,dataCodewordsPerBlock:48}]},{ecCodewordsPerBlock:30,ecBlocks:[{numBlocks:43,dataCodewordsPerBlock:24},{numBlocks:22,dataCodewordsPerBlock:25}]},{ecCodewordsPerBlock:30,ecBlocks:[{numBlocks:10,dataCodewordsPerBlock:15},{numBlocks:67,dataCodewordsPerBlock:16}]}]},{infoBits:167017,versionNumber:40,alignmentPatternCenters:[6,30,58,86,114,142,170],errorCorrectionLevels:[{ecCodewordsPerBlock:30,ecBlocks:[{numBlocks:19,dataCodewordsPerBlock:118},{numBlocks:6,dataCodewordsPerBlock:119}]},{ecCodewordsPerBlock:28,ecBlocks:[{numBlocks:18,dataCodewordsPerBlock:47},{numBlocks:31,dataCodewordsPerBlock:48}]},{ecCodewordsPerBlock:30,ecBlocks:[{numBlocks:34,dataCodewordsPerBlock:24},{numBlocks:34,dataCodewordsPerBlock:25}]},{ecCodewordsPerBlock:30,ecBlocks:[{numBlocks:20,dataCodewordsPerBlock:15},{numBlocks:61,dataCodewordsPerBlock:16}]}]}]},function(o,e,r){"use strict";Object.defineProperty(e,"__esModule",{value:!0});var t=r(0);function c(o,e,r,t){var c=o.x-e.x+r.x-t.x,s=o.y-e.y+r.y-t.y;if(0===c&&0===s)return{a11:e.x-o.x,a12:e.y-o.y,a13:0,a21:r.x-e.x,a22:r.y-e.y,a23:0,a31:o.x,a32:o.y,a33:1};var a=e.x-r.x,n=t.x-r.x,d=e.y-r.y,l=t.y-r.y,i=a*l-n*d,B=(c*l-n*s)/i,k=(a*s-c*d)/i;return{a11:e.x-o.x+B*e.x,a12:e.y-o.y+B*e.y,a13:B,a21:t.x-o.x+k*t.x,a22:t.y-o.y+k*t.y,a23:k,a31:o.x,a32:o.y,a33:1}}e.extract=function(o,e){for(var r,s,a=function(o,e,r,t){var s=c(o,e,r,t);return{a11:s.a22*s.a33-s.a23*s.a32,a12:s.a13*s.a32-s.a12*s.a33,a13:s.a12*s.a23-s.a13*s.a22,a21:s.a23*s.a31-s.a21*s.a33,a22:s.a11*s.a33-s.a13*s.a31,a23:s.a13*s.a21-s.a11*s.a23,a31:s.a21*s.a32-s.a22*s.a31,a32:s.a12*s.a31-s.a11*s.a32,a33:s.a11*s.a22-s.a12*s.a21}}({x:3.5,y:3.5},{x:e.dimension-3.5,y:3.5},{x:e.dimension-6.5,y:e.dimension-6.5},{x:3.5,y:e.dimension-3.5}),n=c(e.topLeft,e.topRight,e.alignmentPattern,e.bottomLeft),d=(s=a,{a11:(r=n).a11*s.a11+r.a21*s.a12+r.a31*s.a13,a12:r.a12*s.a11+r.a22*s.a12+r.a32*s.a13,a13:r.a13*s.a11+r.a23*s.a12+r.a33*s.a13,a21:r.a11*s.a21+r.a21*s.a22+r.a31*s.a23,a22:r.a12*s.a21+r.a22*s.a22+r.a32*s.a23,a23:r.a13*s.a21+r.a23*s.a22+r.a33*s.a23,a31:r.a11*s.a31+r.a21*s.a32+r.a31*s.a33,a32:r.a12*s.a31+r.a22*s.a32+r.a32*s.a33,a33:r.a13*s.a31+r.a23*s.a32+r.a33*s.a33}),l=t.BitMatrix.createEmpty(e.dimension,e.dimension),i=function(o,e){var r=d.a13*o+d.a23*e+d.a33;return{x:(d.a11*o+d.a21*e+d.a31)/r,y:(d.a12*o+d.a22*e+d.a32)/r}},B=0;B<e.dimension;B++)for(var k=0;k<e.dimension;k++){var u=i(k+.5,B+.5);l.set(k,B,o.get(Math.floor(u.x),Math.floor(u.y)))}return{matrix:l,mappingFunction:i}}},function(o,e,r){"use strict";Object.defineProperty(e,"__esModule",{value:!0});var t=function(o,e){return Math.sqrt(Math.pow(e.x-o.x,2)+Math.pow(e.y-o.y,2))};function c(o){return o.reduce(function(o,e){return o+e})}function s(o,e,r,c){var s,a,n,d,l=[{x:Math.floor(o.x),y:Math.floor(o.y)}],i=Math.abs(e.y-o.y)>Math.abs(e.x-o.x);i?(s=Math.floor(o.y),a=Math.floor(o.x),n=Math.floor(e.y),d=Math.floor(e.x)):(s=Math.floor(o.x),a=Math.floor(o.y),n=Math.floor(e.x),d=Math.floor(e.y));for(var B=Math.abs(n-s),k=Math.abs(d-a),u=Math.floor(-B/2),C=s<n?1:-1,m=a<d?1:-1,f=!0,w=s,P=a;w!==n+C;w+=C){var v=i?P:w,h=i?w:P;if(r.get(v,h)!==f&&(f=!f,l.push({x:v,y:h}),l.length===c+1))break;if((u+=k)>0){if(P===d)break;P+=m,u-=B}}for(var y=[],p=0;p<c;p++)l[p]&&l[p+1]?y.push(t(l[p],l[p+1])):y.push(0);return y}function a(o,e,r,t){var c,a=e.y-o.y,n=e.x-o.x,d=s(o,e,r,Math.ceil(t/2)),l=s(o,{x:o.x-n,y:o.y-a},r,Math.ceil(t/2)),i=d.shift()+l.shift()-1;return(c=l.concat(i)).concat.apply(c,d)}function n(o,e){var r=c(o)/c(e),t=0;return e.forEach(function(e,c){t+=Math.pow(o[c]-e*r,2)}),{averageSize:r,error:t}}function d(o,e,r){try{var t=a(o,{x:-1,y:o.y},r,e.length),c=a(o,{x:o.x,y:-1},r,e.length),s=a(o,{x:Math.max(0,o.x-o.y)-1,y:Math.max(0,o.y-o.x)-1},r,e.length),d=a(o,{x:Math.min(r.width,o.x+o.y)+1,y:Math.min(r.height,o.y+o.x)+1},r,e.length),l=n(t,e),i=n(c,e),B=n(s,e),k=n(d,e),u=Math.sqrt(l.error*l.error+i.error*i.error+B.error*B.error+k.error*k.error),C=(l.averageSize+i.averageSize+B.averageSize+k.averageSize)/4;return u+(Math.pow(l.averageSize-C,2)+Math.pow(i.averageSize-C,2)+Math.pow(B.averageSize-C,2)+Math.pow(k.averageSize-C,2))/C}catch(o){return 1/0}}function l(o,e){for(var r=Math.round(e.x);o.get(r,Math.round(e.y));)r--;for(var t=Math.round(e.x);o.get(t,Math.round(e.y));)t++;for(var c=(r+t)/2,s=Math.round(e.y);o.get(Math.round(c),s);)s--;for(var a=Math.round(e.y);o.get(Math.round(c),a);)a++;return{x:c,y:(s+a)/2}}function i(o,e,r,s,n){var l,i,B;try{l=function(o,e,r,s){var n=(c(a(o,r,s,5))/7+c(a(o,e,s,5))/7+c(a(r,o,s,5))/7+c(a(e,o,s,5))/7)/4;if(n<1)throw new Error("Invalid module size");var d=Math.round(t(o,e)/n),l=Math.round(t(o,r)/n),i=Math.floor((d+l)/2)+7;switch(i%4){case 0:i++;break;case 2:i--}return{dimension:i,moduleSize:n}}(s,r,n,o),i=l.dimension,B=l.moduleSize}catch(o){return null}var k=r.x-s.x+n.x,u=r.y-s.y+n.y,C=(t(s,n)+t(s,r))/2/B,m=1-3/C,f={x:s.x+m*(k-s.x),y:s.y+m*(u-s.y)},w=e.map(function(e){var r=(e.top.startX+e.top.endX+e.bottom.startX+e.bottom.endX)/4,s=(e.top.y+e.bottom.y+1)/2;if(o.get(Math.floor(r),Math.floor(s))){var a=[e.top.endX-e.top.startX,e.bottom.endX-e.bottom.startX,e.bottom.y-e.top.y+1];c(a);return{x:r,y:s,score:d({x:Math.floor(r),y:Math.floor(s)},[1,1,1],o)+t({x:r,y:s},f)}}}).filter(function(o){return!!o}).sort(function(o,e){return o.score-e.score});return{alignmentPattern:C>=15&&w.length?w[0]:f,dimension:i}}e.locate=function(o){for(var e=[],r=[],s=[],a=[],n=function(t){for(var n=0,d=!1,l=[0,0,0,0,0],i=function(e){var s=o.get(e,t);if(s===d)n++;else{l=[l[1],l[2],l[3],l[4],n],n=1,d=s;var i=c(l)/7,B=Math.abs(l[0]-i)<i&&Math.abs(l[1]-i)<i&&Math.abs(l[2]-3*i)<3*i&&Math.abs(l[3]-i)<i&&Math.abs(l[4]-i)<i&&!s,k=c(l.slice(-3))/3,u=Math.abs(l[2]-k)<k&&Math.abs(l[3]-k)<k&&Math.abs(l[4]-k)<k&&s;if(B){var C=e-l[3]-l[4],m=C-l[2],f={startX:m,endX:C,y:t};(w=r.filter(function(o){return m>=o.bottom.startX&&m<=o.bottom.endX||C>=o.bottom.startX&&m<=o.bottom.endX||m<=o.bottom.startX&&C>=o.bottom.endX&&l[2]/(o.bottom.endX-o.bottom.startX)<1.5&&l[2]/(o.bottom.endX-o.bottom.startX)>.5})).length>0?w[0].bottom=f:r.push({top:f,bottom:f})}if(u){var w,P=e-l[4],v=P-l[3];f={startX:v,y:t,endX:P};(w=a.filter(function(o){return v>=o.bottom.startX&&v<=o.bottom.endX||P>=o.bottom.startX&&v<=o.bottom.endX||v<=o.bottom.startX&&P>=o.bottom.endX&&l[2]/(o.bottom.endX-o.bottom.startX)<1.5&&l[2]/(o.bottom.endX-o.bottom.startX)>.5})).length>0?w[0].bottom=f:a.push({top:f,bottom:f})}}},B=-1;B<=o.width;B++)i(B);e.push.apply(e,r.filter(function(o){return o.bottom.y!==t&&o.bottom.y-o.top.y>=2})),r=r.filter(function(o){return o.bottom.y===t}),s.push.apply(s,a.filter(function(o){return o.bottom.y!==t})),a=a.filter(function(o){return o.bottom.y===t})},B=0;B<=o.height;B++)n(B);e.push.apply(e,r.filter(function(o){return o.bottom.y-o.top.y>=2})),s.push.apply(s,a);var k=e.filter(function(o){return o.bottom.y-o.top.y>=2}).map(function(e){var r=(e.top.startX+e.top.endX+e.bottom.startX+e.bottom.endX)/4,t=(e.top.y+e.bottom.y+1)/2;if(o.get(Math.round(r),Math.round(t))){var s=[e.top.endX-e.top.startX,e.bottom.endX-e.bottom.startX,e.bottom.y-e.top.y+1],a=c(s)/s.length;return{score:d({x:Math.round(r),y:Math.round(t)},[1,1,3,1,1],o),x:r,y:t,size:a}}}).filter(function(o){return!!o}).sort(function(o,e){return o.score-e.score}).map(function(o,e,r){if(e>4)return null;var t=r.filter(function(o,r){return e!==r}).map(function(e){return{x:e.x,y:e.y,score:e.score+Math.pow(e.size-o.size,2)/o.size,size:e.size}}).sort(function(o,e){return o.score-e.score});if(t.length<2)return null;var c=o.score+t[0].score+t[1].score;return{points:[o].concat(t.slice(0,2)),score:c}}).filter(function(o){return!!o}).sort(function(o,e){return o.score-e.score});if(0===k.length)return null;var u=function(o,e,r){var c,s,a,n,d,l,i,B=t(o,e),k=t(e,r),u=t(o,r);return k>=B&&k>=u?(d=(c=[e,o,r])[0],l=c[1],i=c[2]):u>=k&&u>=B?(d=(s=[o,e,r])[0],l=s[1],i=s[2]):(d=(a=[o,r,e])[0],l=a[1],i=a[2]),(i.x-l.x)*(d.y-l.y)-(i.y-l.y)*(d.x-l.x)<0&&(d=(n=[i,d])[0],i=n[1]),{bottomLeft:d,topLeft:l,topRight:i}}(k[0].points[0],k[0].points[1],k[0].points[2]),C=u.topRight,m=u.topLeft,f=u.bottomLeft,w=i(o,s,C,m,f),P=[];w&&P.push({alignmentPattern:{x:w.alignmentPattern.x,y:w.alignmentPattern.y},bottomLeft:{x:f.x,y:f.y},dimension:w.dimension,topLeft:{x:m.x,y:m.y},topRight:{x:C.x,y:C.y}});var v=l(o,C),h=l(o,m),y=l(o,f),p=i(o,s,v,h,y);return p&&P.push({alignmentPattern:{x:p.alignmentPattern.x,y:p.alignmentPattern.y},bottomLeft:{x:y.x,y:y.y},topLeft:{x:h.x,y:h.y},topRight:{x:v.x,y:v.y},dimension:p.dimension}),0===P.length?null:P}}]).default});
