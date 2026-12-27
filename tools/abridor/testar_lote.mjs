// Testes do interpretador de .bat (Node): node tools/abridor/testar_lote.mjs
import path from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
const A = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../../app/src/main/assets/runtimes/abridor/lote.js');
const { Batch, MemoryFiles, arithmetic } = await import(pathToFileURL(A).href);
let failed = 0, count = 0;
async function t(name, src, expected, { input = [], args = [], files = {}, code } = {}) {
    count++;
    let out = ''; const lines = [...input];
    const io = { out: s => { out += s; }, clear: () => { out += '<cls>'; }, color: c => { out += `<cor ${c}>`; }, title: x => { out += `<titulo ${x}>`; },
        readLine: async p => { out += p; return lines.length ? lines.shift() : null; }, readKey: async () => lines.length ? lines.shift() : 'x', sleep: async () => {}, open: async u => { out += `<abrir ${u}>`; return true; }, external: async () => null };
    const b = new Batch(io, new MemoryFiles(files));
    let r;
    const guard = setTimeout(() => b.stop(), 4000);
    try { r = await b.run('@echo off\r\n' + src.split('\n').join('\r\n'), 'C:\\Quil\\teste.bat', args); } catch (e) { out += 'EXCEÇÃO ' + (e.code || e.stack); }
    clearTimeout(guard);
    const got = out.replace(/\r\n/g, '\n').trimEnd();
    if (got !== expected.trimEnd() || (code !== undefined && r !== code)) { failed++; console.log(`FALHOU ${name}\n--- esperado (${code})\n${expected}\n--- veio (${r})\n${got}\n`); }
}
await t('echo e variáveis', 'set nome=Ana Maria\necho Oi, %nome%!\necho.\necho %nome:~0,3%-%nome:~-5%-%nome:Ana=Eva%\necho 100%%', 'Oi, Ana Maria!\n\nAna-Maria-Eva Maria\n100%');
await t('set /a', 'set /a x=(2+3)*4, y=x%%7, z=1^<^<4\nset /a x+=1\necho %x% %y% %z%\nset /a w=0x10-010\necho %w%\nset /a q=1/0\necho %errorlevel%', '21 6 16\n8\nErro: divisão por zero.\n1');
await t('if', 'if "a"=="a" (echo sim) else (echo nao)\nif /i ABC==abc echo ci\nif not 3 gtr 5 echo menor\nif 10 gtr 9 echo numerico\nif defined XYZ (echo def) else echo indef\nif exist nada.txt (\n echo tem\n) else (\n echo falta\n)', 'sim\nci\nmenor\nnumerico\nindef\nfalta');
await t('goto e laço', 'set n=0\n:volta\nset /a n+=1\necho %n%\nif %n% lss 3 goto volta\ngoto fim\necho nunca\n:fim\necho fim', '1\n2\n3\nfim');
await t('for', 'for %%i in (a b "c d") do echo [%%i] [%%~i]\nfor /l %%i in (1,2,5) do echo %%i\nfor /l %%i in (3,-1,1) do (\n  echo n%%i\n)', '[a] [a]\n[b] [b]\n["c d"] [c d]\n1\n3\n5\nn3\nn2\nn1');
await t('expansão tardia', 'setlocal enabledelayedexpansion\nset s=0\nfor %%i in (1 2 3) do (\n  set /a s+=%%i\n  echo !s!\n)\necho total !s!\nendlocal\necho [%s%]', '1\n3\n6\ntotal 6\n[]');
await t('for /f', 'echo um,dois,tres> d.txt\necho ;comentario>> d.txt\necho quatro,cinco,seis>> d.txt\nfor /f "tokens=1,3 delims=," %%a in (d.txt) do echo %%a+%%b\nfor /f "tokens=1* delims= " %%a in ("primeira o resto da linha") do echo %%a^|%%b\nfor /f %%x in (\'dir /b *.txt\') do echo arq %%x', 'um+tres\nquatro+seis\nprimeira|o resto da linha\narq d.txt');
await t('call de rótulo e exit /b', 'call :soma 2 3\necho r=%r% nivel=%errorlevel%\ngoto :eof\n:soma\nset /a r=%1+%2\nexit /b 7', 'r=5 nivel=7');
await t('arquivos', 'md pasta\\sub\necho linha1> pasta\\a.txt\necho linha2>> pasta\\a.txt\ntype pasta\\a.txt\ncopy pasta\\a.txt pasta\\sub >nul\nif exist pasta\\sub\\a.txt echo copiou\nren pasta\\a.txt b.txt\ndir /b pasta\ndel pasta\\b.txt\nif not exist pasta\\b.txt echo apagou\ncd pasta\\sub\necho %cd%\ncd ..\\..\necho %cd%', 'linha1\nlinha2\ncopiou\nb.txt\nsub\napagou\nC:\\Quil\\pasta\\sub\nC:\\Quil');
await t('pipes', '(echo banana\necho abacate\necho caqui) > f.txt\ntype f.txt | sort\ntype f.txt | find "ca" \ntype f.txt | findstr /n "^b"\ntype f.txt | find /c "a"', 'abacate\nbanana\ncaqui\nabacate\ncaqui\n1:banana\n3');
await t('&& || &', 'type nada.txt >nul 2>nul && echo ok || echo falhou\necho a& echo b\nver >nul && echo certo', 'falhou\na\nb\ncerto');
await t('set /p e choice', 'set /p nome=Seu nome: \necho Oi %nome%\nchoice /c SN /m "Continua"\nif errorlevel 2 (echo nao) else echo sim', 'Seu nome: Oi Bia\nContinua [S,N]?N\nnao', { input: ['Bia', 'n'] });
await t('argumentos', 'echo %1-%~2-%~nx3\necho %*\nshift\necho %1\necho %~dp0', 'um-dois tres-c.txt\num "dois tres" C:\\a\\b\\c.txt\n"dois tres"\nC:\\Quil\\', { args: ['um', '"dois tres"', 'C:\\a\\b\\c.txt'] });
await t('desconhecido', 'reg query HKLM\necho %errorlevel%', "'reg' não é reconhecido como um comando interno\nou externo, um programa operável ou um arquivo em lotes.\n9009");
await t('título, cor, cls, start', 'title Meu Programa\ncolor 0A\ncls\nstart https://exemplo.invalid/', '<titulo Meu Programa><cor 0A><cls><abrir https://exemplo.invalid/>');
await t('exit com código', 'echo antes\nexit 5\necho depois', 'antes', { code: 5 });
await t('blocos aninhados', 'set a=1\nif %a%==1 (\n  if exist nada (\n    echo x\n  ) else (\n    for %%i in (1 2) do (\n      if %%i==2 echo dois\n    )\n  )\n)\necho fim (com parenteses)', 'dois\nfim (com parenteses)');
await t('continuação ^ e escape', 'echo parte1 ^\nparte2\necho a ^& b ^> c', 'parte1 parte2\na & b > c');
await t('chamar outro bat', 'call outro.bat X\necho voltou', 'outro X\nvoltou', { files: { 'C:\\Quil\\outro.bat': '@echo off\r\necho outro %1\r\nexit /b 0\r\necho nunca' } });
await t('laço infinito para', ':a\ngoto a', 'EXCEÇÃO aborted');
await t('comentários', 'rem isto (nao abre\n:: nem isto (\necho ok', 'ok');
await t('comparação com aspas e espaços', 'set x=a b\nif "%x%" == "a b" echo igual\nif not "%x%"=="" echo cheio', 'igual\ncheio');
await t('menu', ':menu\necho 1) Sair\nset /p op=Opcao: \nif "%op%"=="1" goto sair\necho invalida\ngoto menu\n:sair\necho tchau', '1) Sair\nOpcao: invalida\n1) Sair\nOpcao: tchau', { input: ['9', '1'] });
void arithmetic;
console.log(failed ? `${failed} de ${count} falharam` : `OK (${count} testes)`); process.exit(failed ? 1 : 0);
