// Shared by the site and Android WebView. Tile credentials stay at the gateway.
window.TempoMap = (() => {
  // Both domains serve the same Moscow endpoint. Try the other one on a network timeout.
  const athlete='https://svtp.duckdns.org', coach='https://coach.svtp.duckdns.org';
  let active=location.origin===coach ? coach : athlete;
  let registered=false;
  async function loadTile(request, cancel) {
    const path=request.url.slice('tempo://'.length);
    if(!/^dgis\/\d{2}\/\d+\/\d+\.png$/.test(path))throw Error('Invalid map path');
    const first=active;
    for(const host of [first,first===athlete?coach:athlete]){
      if(cancel.signal.aborted)throw new DOMException('Aborted','AbortError');
      const ctrl=new AbortController();
      const stop=()=>ctrl.abort();
      cancel.signal.addEventListener('abort',stop);
      const timer=setTimeout(stop,host===first?4200:7000);
      try {
        const response=await fetch(host+'/map/'+path,{credentials:'omit',signal:ctrl.signal,referrerPolicy:'no-referrer'});
        if(!response.ok){
          if(host===first && [502,504].includes(response.status))continue;
          throw Error('2GIS HTTP '+response.status);
        }
        const data=await response.arrayBuffer();
        active=host;
        return {data};
      }catch(err){
        if(cancel.signal.aborted || host!==first || err.message?.startsWith('2GIS HTTP'))throw err;
      }finally{
        clearTimeout(timer);
        cancel.signal.removeEventListener('abort',stop);
      }
    }
  }
  const bounds = [[36.9,55.35],[38.25,56.12]];
  const credit = '<a href="https://dev.2gis.ru/" target="_blank" rel="noopener">Работает на API</a> <a href="https://2gis.ru/" target="_blank" rel="noopener">2ГИС</a> · <a href="https://law.2gis.ru/api-rules" target="_blank" rel="noopener">Лицензионное соглашение</a>';
  function raster() {
    return {version:8, sources:{dgis:{
      type:'raster', tiles:['tempo://dgis/{z}/{x}/{y}.png'], tileSize:256,
      minzoom:10,maxzoom:19,bounds:bounds.flat(),attribution:credit
    }}, layers:[{id:'moscow',type:'raster',source:'dgis'}]};
  }

  function create(options, onFailure) {
    if(!registered){
      maplibregl.addProtocol('tempo',loadTile);
      registered=true;
    }
    const node=typeof options.container==='string'?document.getElementById(options.container):options.container;
    const map=new maplibregl.Map({
      maxBounds:bounds, minZoom:9,maxZoom:18,dragRotate:false,pitchWithRotate:false,
      attributionControl:false,...options,style:raster()
    });
    map.touchZoomRotate.disableRotation();
    map.addControl(new maplibregl.NavigationControl({showCompass:false}));
    map.addControl(new maplibregl.AttributionControl({compact:false}));
    let failed=false;
    map.on('error',event=>{
      if(failed || !node.isConnected || event.sourceId!=='dgis' && !event.error?.message?.includes('2GIS HTTP'))return;
      failed=true;
      onFailure();
    });
    return map;
  }

  function link(text,point) {
    const url=new URL('https://2gis.ru/moscow/search/'+encodeURIComponent(text));
    if(point) url.searchParams.set('m',point[1]+','+point[0]+'/16');
    return url.href;
  }
  return {create,link};
})();
