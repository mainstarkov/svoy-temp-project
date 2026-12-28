(async()=>{
  const text=new URLSearchParams(location.hash.slice(1)).get('text')?.slice(0,200)||'';
  const label=document.getElementById('place');
  const route=document.getElementById('route');
  const name=text.replace(/^Москва,\s*/i,'').trim();
  let point=/^\d+(\.\d+)?,\d+(\.\d+)?$/.test(name)?name.split(',').map(Number):null;
  if(!point){
    const stations=await (await fetch('metro.json')).json();
    point=stations.find(s=>s[0].toLowerCase()===name.toLowerCase())?.slice(1,3);
    label.textContent=point?'Метро · '+name:'Уточните место у тренера · '+name;
  }
  const exact=point&&point[0]>=55.35&&point[0]<=56.12&&point[1]>=36.9&&point[1]<=38.25;
  if(text){
    route.href=TempoMap.link(exact?point.join(','):text,exact?point:null);
    route.hidden=false;
  }
  const center=exact?[point[1],point[0]]:[37.6176,55.7558];
  const map=TempoMap.create({container:'map',center,zoom:exact?15:10},()=>{
    label.textContent='Нет связи с картой 2ГИС';
  });
  if(exact)new maplibregl.Marker({color:'#ed7223'}).setLngLat(center).addTo(map);
})().catch(()=>{document.getElementById('place').textContent='Не удалось загрузить карту. Обновите страницу.'});
