const {app, BrowserWindow, WebContentsView, ipcMain, shell, dialog, session} = require('electron');
const path = require('node:path');
const BASE = 'https://nekora.optishield.uk/';
const START = BASE + '#chats/nekora-oficial';
const routes = Object.freeze({official:'chats/nekora-oficial',home:'home',chats:'chats',bots:'bots',profile:'profile'});
const HEIGHT = 54;
let win, remote;
const trusted = raw => {
  try { const u = new URL(raw); return u.origin === new URL(BASE).origin && !u.username && !u.password; }
  catch { return false; }
};
function external(url) {
  try { const u = new URL(url); if (['http:', 'https:'].includes(u.protocol)) shell.openExternal(u.href).catch(()=>{}); }
  catch {}
}
function navigate(route) {
  if (!remote || remote.webContents.isDestroyed()) return;
  const wc = remote.webContents;
  if (route === 'reload') return wc.reload();
  if (route === 'back') {
    if (wc.navigationHistory.canGoBack()) return wc.navigationHistory.goBack();
    route = 'chats';
  }
  if (!Object.hasOwn(routes, route)) return;
  const target = routes[route];
  if (!trusted(wc.getURL())) return wc.loadURL(BASE + '#' + target).catch(()=>{});
  wc.executeJavaScript(`(()=>{if(typeof go==='function'&&document.querySelector('#frame')){const [r,id]=${JSON.stringify(target)}.split('/');go(r,id)}else{location.hash=${JSON.stringify(target)};location.reload()}})()`).catch(()=>{});
}
function fit() {
  if (!win || win.isDestroyed() || !remote) return;
  const [width,height] = win.getContentSize();
  remote.setBounds({x:0,y:HEIGHT,width,height:Math.max(0,height-HEIGHT)});
}
function createWindow() {
  const ses = session.fromPartition('persist:nekora');
  ses.setPermissionCheckHandler((_wc, permission, origin) =>
    trusted(origin) && ['media','fullscreen'].includes(permission));
  ses.setPermissionRequestHandler((wc, permission, callback, details) => {
    if (!trusted(wc.getURL()) || !trusted(details.requestingUrl || wc.getURL())) return callback(false);
    if (permission === 'fullscreen') return callback(true);
    if (permission !== 'media') return callback(false);
    dialog.showMessageBox(win,{type:'question',title:'Permisos de Nekora',
      message:'¿Permitir a Nekora utilizar el micrófono o la cámara?',buttons:['No permitir','Permitir'],defaultId:0,cancelId:0})
      .then(r=>callback(r.response===1)).catch(()=>callback(false));
  });
  win = new BrowserWindow({
    width:1280,height:820,minWidth:740,minHeight:490,
    title:'Nekora',icon:path.join(__dirname,'icon.png'),
    titleBarStyle:'hidden',titleBarOverlay:{color:'#e4dbf0',symbolColor:'#39294d',height:HEIGHT},
    backgroundColor:'#e4dbf0',
    ...(process.platform==='win32'?{backgroundMaterial:'acrylic'}:{}),
    webPreferences:{preload:path.join(__dirname,'preload.js'),contextIsolation:true,nodeIntegration:false,sandbox:true}
  });
  win.webContents.setWindowOpenHandler(()=>({action:'deny'}));
  win.webContents.on('will-navigate',e=>e.preventDefault());
  remote = new WebContentsView({webPreferences:{
    partition:'persist:nekora',contextIsolation:true,nodeIntegration:false,sandbox:true,
    webSecurity:true,allowRunningInsecureContent:false
  }});
  win.contentView.addChildView(remote);
  const wc = remote.webContents;
  wc.on('will-navigate',(e,url)=>{if(!trusted(url)){e.preventDefault();external(url);}});
  wc.on('will-redirect',(e,url)=>{if(!trusted(url)){e.preventDefault();}});
  wc.setWindowOpenHandler(({url})=>{
    if(trusted(url)) wc.loadURL(url).catch(()=>{}); else external(url);
    return {action:'deny'};
  });
  let watcherInstalled=false;
  wc.on('did-finish-load',()=>{
    if(watcherInstalled || !trusted(wc.getURL()))return;
    watcherInstalled=true;
    wc.executeJavaScript(`(()=>{const target='#chats/nekora-oficial';const timer=setInterval(()=>{if(!document.querySelector('#frame'))return;if(location.hash===target){clearInterval(timer);return;}if(location.hash==='#home'){clearInterval(timer);if(typeof go==='function')go('chats','nekora-oficial');else{location.hash=target;location.reload()}}},350);setTimeout(()=>clearInterval(timer),1800000)})()`).catch(()=>{});
  });
  wc.on('did-fail-load',(_e,code,_desc,_url,main)=>{if(main&&code!==-3&&!win.isDestroyed())win.webContents.send('network-error');});
  win.on('resize',fit);
  win.on('closed',()=>{if(remote&&!remote.webContents.isDestroyed())remote.webContents.close();remote=null;win=null;});
  win.loadFile('shell.html');
  wc.loadURL(START).catch(()=>{});
  fit();
}
ipcMain.on('nekora:navigate',(event,route)=>{
  if(win && event.sender===win.webContents && typeof route==='string') navigate(route);
});
app.whenReady().then(createWindow);
app.on('window-all-closed',()=>app.quit());
