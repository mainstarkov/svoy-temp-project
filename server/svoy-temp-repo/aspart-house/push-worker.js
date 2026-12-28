self.addEventListener('push', event => {
  let payload={};
  try { payload=event.data?.json()||{}; } catch {}
  const path=typeof payload.path==='string' && /^\/account(?:\?settings=(?:signin|login))?#(?:chat\/(?:support|[a-f0-9-]{36})|chats|cabinet)$/.test(payload.path)
    ?payload.path:'/account#chats';
  event.waitUntil(self.registration.showNotification('Свой темп',{
    body:typeof payload.body==='string'?payload.body:'У вас новое уведомление.',
    icon:'/app-icon-192.png',
    tag:path,
    data:{path},
  }));
});

self.addEventListener('notificationclick', event => {
  event.notification.close();
  event.waitUntil((async ()=>{
    const target=new URL(event.notification.data?.path||'/',self.location.origin);
    if (target.origin!==self.location.origin) return;
    const windows=await self.clients.matchAll({type:'window',includeUncontrolled:true});
    const client=windows.find(window=>window.url===target.href)||windows[0];
    if (client) {
      if (client.url!==target.href) await client.navigate(target.href);
      await client.focus();
    } else await self.clients.openWindow(target.href);
  })());
});
