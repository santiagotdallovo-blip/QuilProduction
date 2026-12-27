const $ = (id) => document.getElementById(id);

async function main() {
  if (!window.Quil) { $('msg').textContent = 'Abra este pacote no Quil Production.'; return; }
  const db = await Quil.sql.open('itens.db');
  await db.exec('CREATE TABLE IF NOT EXISTS itens(id INTEGER PRIMARY KEY, texto TEXT NOT NULL)');

  async function render() {
    const itens = await db.query('SELECT id, texto FROM itens ORDER BY id DESC LIMIT 200');
    $('lista').replaceChildren(...itens.map((i) => {
      const li = document.createElement('li');
      const del = document.createElement('button');
      del.textContent = 'Apagar';
      del.onclick = async () => { await db.exec('DELETE FROM itens WHERE id = ?', [i.id]); render(); };
      li.append(Object.assign(document.createElement('span'), { textContent: i.texto }), del);
      return li;
    }));
  }

  $('novo').onsubmit = async (ev) => {
    ev.preventDefault();
    await db.exec('INSERT INTO itens(texto) VALUES (?)', [$('texto').value.trim()]);
    $('texto').value = '';
    render();
  };
  render();
  // Quil 4.4+: formulário de feedback do Quil (versões antigas não têm: o botão some)
  if (!Quil.feedback) $('feedback').hidden = true;
  else $('feedback').onclick = () => Quil.feedback.open({ screen: 'lista' }).catch((e) => { $('msg').textContent = e.message; });
}

main().catch((e) => {
  $('msg').textContent = 'Falhou: ' + e.message;
  if (window.Quil && Quil.errors) Quil.errors.report(e, { code: 'iniciar' }).catch(() => {});
});
