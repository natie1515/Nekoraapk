const {contextBridge,ipcRenderer}=require('electron');
contextBridge.exposeInMainWorld('nekora', {
  navigate: route=>ipcRenderer.send('nekora:navigate',route),
  onNetworkError: callback=>ipcRenderer.on('network-error',()=>callback())
});
