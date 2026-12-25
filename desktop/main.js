const {app, BrowserWindow, shell, dialog, session} = require('electron');
const path = require('node:path');
const BASE = 'https://nekora.optishield.uk/';
const START = BASE + '#home';
let win;
const trusted = raw => {
  try { const u = new URL(raw); return u.origin === new URL(BASE).origin && !u.username && !u.password; }
  catch { return false; }
};
function external(url) {
  try { const u = new URL(url); if (['http:', 'https:'].includes(u.protocol)) shell.openExternal(u.href).catch(()=>{}); }
  catch {}
}
function back(wc) {
  if (!trusted(wc.getURL())) return wc.loadURL(START).catch(()=>{});
  return wc.executeJavaScript(`(()=>{
    if(typeof window.nekoraBack==='function')return window.nekoraBack();
    if(typeof go==='function'){
      if(location.hash.startsWith('#chats/'))go('chats');
      else if(location.hash!=='#home')go('home');
      return true;
    }
    return false;
  })()`).then(ok=>{if(!ok)wc.loadURL(START).catch(()=>{})}).catch(()=>{});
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
  // La página ocupa toda el área del contenido; no hay barra de navegación adicional.
  // Se conserva el marco nativo de Windows (minimizar, maximizar, cerrar y mover).
  win = new BrowserWindow({
    width:1280,height:820,minWidth:740,minHeight:490,
    title:'Nekora',icon:path.join(__dirname,'icon.png'),
    autoHideMenuBar:true,backgroundColor:'#e4dbf0',
    ...(process.platform==='win32'?{backgroundMaterial:'acrylic'}:{}),
    webPreferences:{
      partition:'persist:nekora',contextIsolation:true,nodeIntegration:false,sandbox:true,
      webSecurity:true,allowRunningInsecureContent:false
    }
  });
  win.setMenu(null);
  const wc = win.webContents;
  wc.on('will-navigate',(e,url)=>{if(!trusted(url)){e.preventDefault();external(url);}});
  wc.on('will-redirect',(e,url)=>{if(!trusted(url)){e.preventDefault();}});
  wc.setWindowOpenHandler(({url})=>{
    if(trusted(url)) wc.loadURL(url).catch(()=>{}); else external(url);
    return {action:'deny'};
  });
  // Atajos nativos sin necesidad de una barra de botones.
  wc.on('before-input-event',(e,input)=>{
    if(input.type!=='keyDown'||input.isAutoRepeat)return;
    if(input.alt&&input.key==='ArrowLeft'){e.preventDefault();void back(wc);}
    else if(input.key==='F5'||((input.control||input.meta)&&input.key.toLowerCase()==='r')){e.preventDefault();wc.reload();}
  });
  let errorDialog=false;
  wc.on('did-fail-load',(_e,code,_desc,_url,main)=>{
    if(!main||code===-3||errorDialog||!win||win.isDestroyed())return;
    errorDialog=true;
    dialog.showMessageBox(win,{type:'warning',title:'Nekora',message:'No se pudo conectar con Nekora Social.',
      detail:'Comprueba la conexión y vuelve a intentarlo.',buttons:['Cerrar','Reintentar'],defaultId:1,cancelId:0})
      .then(r=>{if(!win||win.isDestroyed())return;if(r.response===1)wc.loadURL(START).catch(()=>{});else win.close();})
      .catch(()=>{}).finally(()=>{errorDialog=false});
  });
  win.on('closed',()=>{win=null;});
  wc.loadURL(START).catch(()=>{});
}
app.whenReady().then(createWindow);
app.on('window-all-closed',()=>app.quit());
