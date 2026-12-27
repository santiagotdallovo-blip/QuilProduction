let total = 0;
function somar(n) { total = total + n; }
document.getElementById("mais").onclick = () => { somar(1); mostrar(); };
document.getElementById("zerar").onclick = () => { total = 0; mostrar(); };
function mostrar() { document.getElementById("total").textContent = total; }
