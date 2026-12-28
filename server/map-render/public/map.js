const details = document.querySelector('#details');
const openMap = document.querySelector('#open');
async function showCoaches() {
  let failed=false;
  const fail=()=>{
    failed=true;
    details.textContent='Не удалось загрузить карту. Проверьте подключение или откройте 2ГИС отдельно.';
  };
  const map=TempoMap.create({container:'city', center:[37.6176,55.7558],zoom:10},fail);
  const response = await fetch('/api/state', {credentials: 'omit'});
  if (!response.ok) throw new Error('Coach list unavailable');
  const {coaches = []} = await response.json();
  const groups = new Map();
  const demos=typeof winterCoaches==='function'?winterCoaches():[];
  for (const coach of [...coaches.filter(c=>!c.samplePhoto),...demos]) {
    const point = coach.trainingPoint || coach.point;
    if (!Array.isArray(point) || point.length !== 2 || !point.every(Number.isFinite)) continue;
    const key = point.map(value => value.toFixed(5)).join(',');
    if (!groups.has(key)) groups.set(key, {point, coaches: []});
    groups.get(key).coaches.push(coach);
  }
  const bounds = new maplibregl.LngLatBounds();
  for (const {coaches,point} of groups.values()) {
    const pin = document.createElement('button');
    pin.type = 'button';
    pin.className = 'marker';
    const names = coaches.map(coach => coach.name || 'Тренер');
    pin.setAttribute('aria-label', names.join(', '));
    pin.textContent = names.length > 1 ? String(names.length) : names[0].split(/\s+/).slice(0, 2).map(name => name[0]).join('');
    if(coaches.length===1 && coaches[0].samplePhoto){
      const image=new Image();
      image.alt='';
      image.src=coaches[0].samplePhoto;
      pin.classList.add('winter-pin');
      pin.setAttribute('aria-label',names[0]+' · Демо');
      pin.replaceChildren(image);
    }
    pin.onclick = () => {
      details.textContent = coaches.map((coach, i) => [coach.samplePhoto?'Демо · '+names[i]:names[i], coach.sport, 'м. '+coach.place].filter(Boolean).join(' · ')).join(' / ');
      openMap.href=TempoMap.link(point.join(','),point);
    };
    const position=[point[1],point[0]];
    bounds.extend(position);
    new maplibregl.Marker({element:pin}).setLngLat(position).addTo(map);
  }
  if(groups.size)map.fitBounds(bounds,{padding:48,maxZoom:14,duration:0});
  if(!failed)details.textContent=groups.size?(demos.length?'Нажмите на фото. В шапках — демо-тренеры.':'Нажмите на метку, чтобы увидеть тренера.'):'Пока нет тренеров с отмеченным местом занятий.';
}
showCoaches().catch(()=>{details.textContent='Карта или список тренеров сейчас недоступны.';});
