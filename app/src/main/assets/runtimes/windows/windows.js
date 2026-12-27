// Programas do Windows (16 e 32 bits) dentro da página: Boxedwine (GPL-2.0-or-later) com o Wine 11, sem internet e sem nada instalado no aparelho.
// import { abrir } from '/_quil/runtime/windows/windows.js'
const AQUI = new URL('./', import.meta.url).href;

/**
 * Abre um programa. opções:
 *   arquivos      [{ path, bytes | url }]  a pasta do programa (vira C:\Programa) e, com o prefixo raiz/, o que ele mudou no Windows antes
 *   principal     caminho do .exe, .bat, .cmd ou .msi dentro da pasta
 *   argumentos    [texto]
 *   tela          { width, height, bits: 8|16|32, esticar, nitido }
 *   console       true = abre a janela de texto do Windows, onde a pessoa digita (programas que fazem perguntas); false = a saída vem em onSaida
 *   som, ritmo(pintar): quem decide quando o quadro vai para a tela, registro: [{ chave, nome, valor, tipo }], ambiente: { NOME: valor }
 *   rapido        true = traduz para WebAssembly enquanto roda (padrão); false = interpretador, para programas que falham no modo rápido
 *   onSaida(texto), onEstado(nome), onTela({width,height}), onFim({codigo}), onErro(mensagem), onMotor(linha)
 */
export function abrir(o) {
    if (!o.principal) throw new Error('diga qual arquivo abrir (principal)');
    const quadro = document.createElement('iframe');
    quadro.title = 'Programa do Windows'; quadro.allow = 'autoplay; fullscreen; gamepad';
    quadro.style.cssText = 'border:0;width:100%;height:100%;display:block;background:#000';
    let comandos = null, prontos = []; const inicio = performance.now();
    const estado = { fase: 'carregando', saida: '', codigo: null, ms: null, erro: null, motor: [] };
    let acabou; const fim = new Promise((r) => { acabou = r; });
    quadro.quil = {
        principal: o.principal.replace(/\\/g, '/'), argumentos: o.argumentos || [], apagados: o.apagados || [], registro: o.registro || [], ambiente: o.ambiente || {},
        tela: Object.assign({ width: 800, height: 600, bits: 32 }, o.tela), console: !!o.console, som: o.som !== false, ritmo: o.ritmo || null, motor: o.rapido === false ? 'motor' : 'motor-jit',
        async *arquivos() {
            const lista = o.arquivos || [];
            for (let i = 0; i < lista.length; i += 8) {
                const lote = await Promise.all(lista.slice(i, i + 8).map(async (f) => {
                    if (f.bytes) return { path: f.path, bytes: f.bytes instanceof Uint8Array ? f.bytes : new Uint8Array(f.bytes) };
                    const r = await fetch(f.url); if (!r.ok) throw new Error(`não foi possível ler ${f.path} (${r.status})`);
                    return { path: f.path, bytes: new Uint8Array(await r.arrayBuffer()) };
                }));
                yield* lote;
            }
        },
        ligar(c) { comandos = c; prontos.forEach((f) => f(c)); prontos = []; },
        evento(tipo, d) {
            if (tipo === 'saida') { estado.saida = (estado.saida + d).slice(-400000); o.onSaida?.(d); }
            else if (tipo === 'estado') { estado.fase = d; o.onEstado?.(d); }
            else if (tipo === 'pronto') { estado.fase = 'rodando'; estado.ms = Math.round(performance.now() - inicio); o.onEstado?.('rodando'); }
            else if (tipo === 'tela') o.onTela?.(d);
            else if (tipo === 'erro') { estado.erro = d; o.onErro?.(d); }
            else if (tipo === 'fim') { estado.fase = 'terminou'; estado.codigo = d.codigo; o.onFim?.(d); acabou(d); }
            else { estado.motor.push(d); if (estado.motor.length > 200) estado.motor.shift(); o.onMotor?.(d); }
        },
    };
    quadro.src = AQUI + 'tela.html';
    const com = (fn) => comandos ? fn(comandos) : new Promise((r) => prontos.push((c) => r(fn(c))));
    return {
        quadro, estado, fim,
        tecla: (code, baixa) => com((c) => c.tecla(code, baixa)),
        tocar: async (code, ms = 60) => { await com((c) => c.tecla(code, true)); setTimeout(() => com((c) => c.tecla(code, false)), ms); },
        mover: (dx, dy) => com((c) => c.mover(dx, dy)), botao: (n, baixo) => com((c) => c.botao(n, baixo)),
        escrever: (s) => com((c) => c.escrever(s)), mudancas: () => com((c) => c.mudancas()), esquecer: (paths) => com((c) => c.esquecer(paths)), quadros: () => comandos ? comandos.quadros() : 0,
        ajustar: (x) => com((c) => c.ajustar(x)), imagem: () => com((c) => c.imagem()), memoria: () => comandos ? comandos.memoria() : 0,
        fechar() { if (estado.codigo === null) { estado.fase = 'fechado'; acabou({ codigo: null }); } quadro.remove(); quadro.src = 'about:blank'; },
    };
}
export const versao = { motor: 'Boxedwine 26.1.1 (26R2 build 28)', wine: '11.0', bits: [16, 32] };
