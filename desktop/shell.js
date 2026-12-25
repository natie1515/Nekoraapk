const status=document.getElementById('status');
document.querySelectorAll('button[data-route]').forEach(button=>{
  button.addEventListener('click',()=>{status.textContent='';window.nekora.navigate(button.dataset.route);});
});
window.nekora.onNetworkError(()=>{status.textContent='Sin conexión · Recargar';});
