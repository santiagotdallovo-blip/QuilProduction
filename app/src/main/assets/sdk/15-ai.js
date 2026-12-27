  // ============================================================ hardware, computação (CPU/GPU) e modelos de linguagem

  var nextGeneration = 1;

  ext.hardware = {
    /** Perfil do aparelho (CPU, memória, GPU declarada, codecs, temperatura) em JSON, para o app escolher como computar. */
    profile: function () { return call('hardware.profile'); },
    /**
     * (4.12.0) A decisão pronta para este aparelho: {tier: 'basic'|'medium'|'high', source: 'auto'|'user', reasons, choices: {quality, pixelRatio, fps,
     * shadows, antialias, textureMax, threads, maxModelMb, contextSize}, measured}. O usuário pode trocar a faixa em Ajustes e em Detalhes;
     * calor e economia de energia baixam as escolhas do momento, então pergunte de novo quando watchThermal avisar.
     */
    tier: function () { return call('hardware.tier'); },
    /** {status: 'none'…'shutdown', headroom10s, powerSave, batteryPercent, charging, batteryTemperatureC} */
    thermal: function () { return call('hardware.thermal'); },
    /** fn(estado) quando o Android mudar o nível de aquecimento -> {close()} */
    watchThermal: function (fn) {
      return call('hardware.watchThermal').then(function (r) {
        listen(r.sid, function (ev, d) { if (ev === 'hardware.thermal') fn(d); });
        return { close: function () { return closeStream(r.sid); } };
      });
    }
  };

  // ------------------------------------------------------------------ computação

  function gpuRun(o) {
    var buffers = (o.buffers || []).map(function (b) {
      var spec = { binding: b.binding, read: !!b.read };
      // bytes crus: a ponte manda em quadro binário (ou base64 num WebView antigo)
      if (b.data !== undefined && b.data !== null) spec.b64 = bytesOf(b.data); else spec.size = b.size;
      return spec;
    });
    return call('compute.gpuRun', { shader: String(o.shader), buffers: buffers, dispatch: o.dispatch, timeout: o.timeout }).then(function (r) {
      var outputs = {};
      r.outputs.forEach(function (x) { outputs[x.binding] = outBytes(x.b64); });
      return { outputs: outputs, computeMs: r.computeMs, compileMs: r.compileMs, renderer: r.renderer, backend: r.backend };
    });
  }

  // V5 §14: Vulkan Compute no processo isolado da GPU. GLSL 450 (compilado no aparelho) ou SPIR-V pronto.
  function bytesOf(d) { return ArrayBuffer.isView(d) ? new Uint8Array(d.buffer, d.byteOffset, d.byteLength) : new Uint8Array(d); }
  /** Saída da GPU: Uint8Array (quadro binário) ou base64 (WebView sem ArrayBuffer). Sempre devolve uma cópia alinhada. */
  function outBytes(v) { return typeof v === 'string' ? b64ToBytes(v) : new Uint8Array(v); }
  function vulkanRun(o) {
    o = o || {};
    var p = { dispatch: o.dispatch, timeout: o.timeout };
    if (o.glsl) p.glsl = String(o.glsl);
    else if (o.spirv) p.spirvB64 = bytesOf(o.spirv);
    else return Promise.reject(QuilError('bad_args', 'Informe glsl ou spirv'));
    if (o.push) p.pushB64 = bytesOf(o.push);
    p.buffers = (o.buffers || []).map(function (b) {
      var spec = { read: !!b.read };
      if (b.data !== undefined && b.data !== null) spec.b64 = bytesOf(b.data); else spec.size = b.size;
      return spec;
    });
    return call('compute.vulkanRun', p).then(function (r) {
      var outputs = {};
      r.outputs.forEach(function (x) { outputs[x.binding] = outBytes(x.b64); });
      return { outputs: outputs, gpuMs: r.gpuMs, submitMs: r.submitMs, totalMs: r.totalMs, compileMs: r.compileMs, device: r.device, backend: 'vulkan' };
    });
  }

  var MATMUL_VK = [
    '#version 450',
    'layout(local_size_x = 8, local_size_y = 8) in;',
    'layout(std430, binding = 0) readonly buffer A { float a[]; };',
    'layout(std430, binding = 1) readonly buffer B { float b[]; };',
    'layout(std430, binding = 2) writeonly buffer C { float c[]; };',
    'layout(push_constant) uniform P { uint m; uint k; uint n; } pc;',
    'void main() {',
    '  uvec2 id = gl_GlobalInvocationID.xy;',
    '  if (id.x >= pc.n || id.y >= pc.m) return;',
    '  float s = 0.0;',
    '  for (uint t = 0u; t < pc.k; t++) s += a[id.y * pc.k + t] * b[t * pc.n + id.x];',
    '  c[id.y * pc.n + id.x] = s;',
    '}'
  ].join('\n');

  function matmulVulkan(a, b, m, k, n) {
    return vulkanRun({
      glsl: MATMUL_VK, dispatch: [Math.ceil(n / 8), Math.ceil(m / 8), 1], push: new Uint32Array([m, k, n]), timeout: 120000,
      buffers: [{ data: a }, { data: b }, { size: m * n * 4, read: true }]
    }).then(function (r) {
      var bytes = r.outputs[2];
      return { data: new Float32Array(bytes.buffer, bytes.byteOffset, m * n), gpuMs: r.gpuMs, computeMs: r.submitMs, renderer: r.device };
    });
  }

  var MATMUL_SHADER = [
    '#version 310 es',
    'precision highp float; precision highp int;',
    'layout(local_size_x = 8, local_size_y = 8) in;',
    'layout(std430, binding = 0) readonly buffer A { float a[]; };',
    'layout(std430, binding = 1) readonly buffer B { float b[]; };',
    'layout(std430, binding = 2) writeonly buffer C { float c[]; };',
    'layout(std430, binding = 3) readonly buffer D { uint m; uint k; uint n; };',
    'void main() {',
    '  uvec2 id = gl_GlobalInvocationID.xy;',
    '  if (id.x >= n || id.y >= m) return;',
    '  float s = 0.0;',
    '  for (uint t = 0u; t < k; t++) s += a[id.y * k + t] * b[t * n + id.x];',
    '  c[id.y * n + id.x] = s;',
    '}'
  ].join('\n');

  function matmulCpu(a, b, m, k, n) {
    var c = new Float32Array(m * n);
    for (var i = 0; i < m; i++) {
      var row = i * n;
      for (var t = 0; t < k; t++) {
        var v = a[i * k + t], at = t * n;
        for (var j = 0; j < n; j++) c[row + j] += v * b[at + j];
      }
    }
    return c;
  }

  function matmulGpu(a, b, m, k, n) {
    return gpuRun({
      shader: MATMUL_SHADER,
      dispatch: [Math.ceil(n / 8), Math.ceil(m / 8), 1],
      buffers: [
        { binding: 0, data: a }, { binding: 1, data: b }, { binding: 2, size: m * n * 4, read: true },
        { binding: 3, data: new Uint32Array([m, k, n]) }
      ],
      timeout: 120000
    }).then(function (r) {
      var bytes = r.outputs[2];
      return { data: new Float32Array(bytes.buffer, bytes.byteOffset, m * n), computeMs: r.computeMs, renderer: r.renderer };
    });
  }

  // V5 §15: OpenCL do fabricante (quando o aparelho oferece aos apps), também no processo isolado.
  function openclRun(o) {
    o = o || {};
    var args = (o.args || []).map(function (a) {
      if (a && a.buffer) {
        var b = a.buffer, spec = { read: !!b.read };
        if (b.data !== undefined && b.data !== null) spec.b64 = bytesOf(b.data); else spec.size = b.size;
        return { buffer: spec };
      }
      return a;
    });
    return call('compute.openclRun', { source: String(o.source || ''), kernel: String(o.kernel || ''), args: args, global: o.global, local: o.local, timeout: o.timeout })
      .then(function (r) {
        var outputs = {};
        r.outputs.forEach(function (x) { outputs[x.binding] = outBytes(x.b64); });
        return { outputs: outputs, gpuMs: r.gpuMs, buildMs: r.buildMs, totalMs: r.totalMs, device: r.device, backend: 'opencl' };
      });
  }

  var MATMUL_CL = [
    '__kernel void matmul(__global const float* a, __global const float* b, __global float* c, int m, int k, int n) {',
    '  int col = get_global_id(0), row = get_global_id(1);',
    '  if (col >= n || row >= m) return;',
    '  float s = 0.0f;',
    '  for (int t = 0; t < k; t++) s += a[row * k + t] * b[t * n + col];',
    '  c[row * n + col] = s;',
    '}'
  ].join('\n');

  function matmulOpenCL(a, b, m, k, n) {
    return openclRun({
      source: MATMUL_CL, kernel: 'matmul', global: [n, m], timeout: 120000,
      args: [{ buffer: { data: a } }, { buffer: { data: b } }, { buffer: { size: m * n * 4, read: true } }, { int: m }, { int: k }, { int: n }]
    }).then(function (r) {
      var bytes = r.outputs[2];
      return { data: new Float32Array(bytes.buffer, bytes.byteOffset, m * n), gpuMs: r.gpuMs, computeMs: r.totalMs, renderer: r.device };
    });
  }

  // ------------------------------------------------------------------ roteador (V5 §13)

  var BACKENDS = ['vulkan', 'gpu', 'opencl', 'cpu'];
  var BENCH_KEY = 'quil.compute.benchmark.v1';
  // abaixo disto (multiplicações-somas) o custo de mandar os dados ao processo da GPU supera o ganho
  var SMALL_WORK = 16000000;
  var capsCache = null;

  function storageGet(k) { try { return JSON.parse(localStorage.getItem(k)); } catch (_) { return null; } }
  function storageSet(k, v) { try { localStorage.setItem(k, JSON.stringify(v)); } catch (_) { /* sem armazenamento: só não persiste */ } }

  function fingerprint() {
    return call('hardware.profile').then(function (p) {
      return [p.device && p.device.manufacturer, p.device && p.device.model, p.soc && p.soc.model, p.android && p.android.sdk, p.cpu && p.cpu.abis && p.cpu.abis[0]].join('|');
    });
  }

  /** O que existe de verdade (abre os dispositivos no processo isolado), guardado durante a página. */
  function capabilities() {
    if (capsCache) return capsCache;
    function probe(method) {
      return call(method).then(function (i) {
        if (i && i.available === false) return { available: false, why: i.reason || 'indisponível' };
        return { available: true, info: i };
      }, function (e) { return { available: false, why: e.code + ': ' + e.message }; });
    }
    capsCache = Promise.all([probe('compute.vulkanInfo'), probe('compute.gpuInfo'), probe('compute.openclInfo')]).then(function (r) {
      return { vulkan: r[0], gpu: r[1], opencl: r[2], cpu: { available: true } };
    });
    return capsCache;
  }

  function savedBenchmark() {
    var b = storageGet(BENCH_KEY);
    if (!b || !b.device || !Array.isArray(b.results)) return Promise.resolve(null);
    return fingerprint().then(function (fp) { return fp === b.device ? b : null; }, function () { return null; });
  }

  /**
   * Escolhe o backend e diz por quê. o: {task:'matmul', m, k, n} ou {work: multiplicações-somas}.
   * -> {backend, reason, measured, candidates:[{backend, available, why?, ms?, correct?}]}
   */
  function route(o) {
    o = o || {};
    var work = o.work || (o.m || 0) * (o.k || 0) * (o.n || 0);
    return Promise.all([capabilities(), savedBenchmark()]).then(function (r) {
      var caps = r[0], bench = r[1];
      var byBackend = {};
      if (bench) bench.results.forEach(function (x) { byBackend[x.backend] = x; });
      var candidates = BACKENDS.map(function (b) {
        var c = { backend: b, available: caps[b].available };
        if (!c.available) c.why = caps[b].why;
        var m = byBackend[b];
        if (m) { c.ms = m.ms; c.correct = !!m.correct; if (m.error) c.error = m.error; }
        return c;
      });
      var usable = candidates.filter(function (c) { return c.available; });
      if (work > 0 && work < SMALL_WORK) {
        return { backend: 'cpu', measured: false, candidates: candidates,
          reason: 'trabalho pequeno (' + work + ' multiplicações): mandar os dados ao processo da GPU custa mais do que calcular na CPU' };
      }
      if (bench) {
        var measured = usable.filter(function (c) { return c.correct && typeof c.ms === 'number'; }).sort(function (x, y) { return x.ms - y.ms; });
        if (measured.length) {
          var best = measured[0], second = measured[1];
          var benchWork = bench.size * bench.size * bench.size;
          // a medição vale para trabalhos de tamanho parecido; muito maior, a GPU costuma ganhar mais do que o medido
          var far = work > benchWork * 8;
          return { backend: best.backend, measured: true, extrapolated: far, candidates: candidates, benchmarkAt: bench.at, benchmarkSize: bench.size,
            reason: 'medido neste aparelho (' + bench.size + '×' + bench.size + ', ' + new Date(bench.at).toISOString().slice(0, 10) + '): ' +
              best.backend + ' ' + best.ms + ' ms' + (second ? ' contra ' + second.backend + ' ' + second.ms + ' ms' : '') + ', resultado conferido com a CPU' +
              (far ? '; este trabalho é ' + Math.round(work / benchWork) + ' vezes maior que o medido: meça com Quil.compute.benchmark({size}) perto deste tamanho' : '') };
        }
      }
      var pick = usable[0];
      return { backend: pick.backend, measured: false, candidates: candidates,
        reason: 'sem medição neste aparelho: ordem padrão (Vulkan, OpenGL ES, OpenCL, CPU) entre os disponíveis; rode Quil.compute.benchmark() para medir' };
    });
  }

  function checkAgainst(reference, data) {
    for (var j = 0; j < reference.length; j++) if (Math.abs(data[j] - reference[j]) > 1e-3 * Math.max(1, Math.abs(reference[j]))) return false;
    return true;
  }

  ext.compute = {
    vulkan: {
      /** O que o driver Vulkan informa (dispositivo, limites, subgrupos, memória, timestamps), no processo isolado. */
      info: function () { return call('compute.vulkanInfo'); },
      /**
       * Kernel Vulkan: {glsl:'#version 450 ...' | spirv: Uint8Array, dispatch:[x,y,z], buffers:[{data|size, read}] (bindings
       * 0..n-1 na ordem), push: TypedArray (até 128 bytes), timeout} -> {outputs:{binding: Uint8Array}, gpuMs, submitMs,
       * totalMs, compileMs, device}. gpuMs = timestamps da GPU (null se o driver não der).
       */
      run: vulkanRun
    },
    opencl: {
      /** Plataformas e dispositivos OpenCL do fabricante, ou {available:false, reason}. */
      info: function () { return call('compute.openclInfo'); },
      /**
       * {source: 'OpenCL C 1.2', kernel: 'nome', args: [{buffer:{data|size, read}} | {int:n} | {float:x}] na ordem do kernel,
       * global:[x,y,z], local?:[x,y,z], timeout} -> {outputs:{índice do argumento: Uint8Array}, gpuMs, buildMs, totalMs, device}
       */
      run: openclRun
    },
    gpu: {
      /** {renderer, vendor, version, extensions, limites} num processo isolado. Erro unsupported sem OpenGL ES 3.1. */
      info: function () { return call('compute.gpuInfo'); },
      /** Compute shader GLSL ES 3.10: {shader, dispatch:[x,y,z], buffers:[{binding, data|size, read}]} */
      run: gpuRun
    },
    /**
     * Aceleradores que o Android declara (NNAPI: CPU, GPU, NPU/DSP) e se um modelo de teste EXECUTOU em cada um, com
     * resultado conferido. npuExecuted só é true com execução real; SDKs do fabricante (QNN, ENN) ficam "not_verified".
     */
    accelerators: function (o) { return call('compute.accelerators', { refresh: !!(o && o.refresh) }); },
    /** Qual backend usar e por quê (medição salva deste aparelho, disponibilidade real e tamanho do trabalho). */
    route: route,
    /**
     * Multiplica matrizes float32 (a: m×k, b: k×n). o.backend: 'auto' (padrão: o roteador escolhe), 'vulkan', 'gpu',
     * 'opencl' ou 'cpu'. Pedindo um backend não há troca silenciosa: se não der, falha.
     * -> {data, backend, ms, route?, fallback?}
     */
    matmul: function (a, b, m, k, n, o) {
      o = o || {};
      var backend = o.backend || 'auto';
      if (!(a instanceof Float32Array) || !(b instanceof Float32Array) || a.length !== m * k || b.length !== k * n) {
        return Promise.reject(QuilError('bad_args', 'a precisa ter m*k valores float32 e b, k*n'));
      }
      if (['auto', 'vulkan', 'gpu', 'opencl', 'cpu'].indexOf(backend) < 0) return Promise.reject(QuilError('bad_args', 'backend: auto, vulkan, gpu, opencl ou cpu'));
      var started = performance.now();
      function cpu(extra) {
        var r = { data: matmulCpu(a, b, m, k, n), backend: 'cpu', ms: performance.now() - started };
        if (extra) for (var key in extra) r[key] = extra[key];
        return r;
      }
      function run(which) {
        var f = which === 'vulkan' ? matmulVulkan : which === 'opencl' ? matmulOpenCL : matmulGpu;
        return f(a, b, m, k, n).then(function (r) {
          return { data: r.data, backend: which, ms: performance.now() - started, gpuMs: r.gpuMs, computeMs: r.computeMs, renderer: r.renderer };
        });
      }
      if (backend === 'cpu') return Promise.resolve().then(function () { return cpu(); });
      if (backend !== 'auto') return run(backend);
      return route({ m: m, k: k, n: n }).then(function (rt) {
        var why = { backend: rt.backend, reason: rt.reason, measured: rt.measured };
        if (rt.backend === 'cpu') return cpu({ route: why });
        return run(rt.backend).then(function (r) { r.route = why; return r; }, function (e) {
          return cpu({ route: why, fallback: rt.backend + ' falhou (' + e.code + ': ' + e.message + '); calculado na CPU' });
        });
      });
    },
    /**
     * Mede a multiplicação n×n em cada backend deste aparelho, com dados reais e resultado conferido com a CPU, e
     * guarda a medição (por app, neste aparelho) para o roteador. o: {size: 32..1024, save: true}
     */
    benchmark: function (o) {
      var n = Math.max(32, Math.min((o && o.size) || 384, 1024));
      var save = !(o && o.save === false);
      var a = new Float32Array(n * n), b = new Float32Array(n * n);
      for (var i = 0; i < n * n; i++) { a[i] = (i % 7) - 3; b[i] = (i % 5) - 2; }
      var result = { size: n, at: Date.now(), results: [] }, reference;
      var chain = ext.compute.matmul(a, b, n, n, n, { backend: 'cpu' }).then(function (c) {
        reference = c.data;
        result.results.push({ backend: 'cpu', ms: Math.round(c.ms), correct: true });
      });
      ['gpu', 'vulkan', 'opencl'].forEach(function (which) {
        chain = chain.then(function () {
          // aquecimento (processo da GPU, compilação do kernel, cache do driver) fora da medição
          return ext.compute.matmul(a, b, n, n, n, { backend: which }).then(function () {}, function () {});
        }).then(function () {
          return ext.compute.matmul(a, b, n, n, n, { backend: which }).then(function (g) {
            result.results.push({ backend: which, ms: Math.round(g.ms), gpuMs: g.gpuMs === undefined ? null : g.gpuMs, computeMs: g.computeMs,
              correct: checkAgainst(reference, g.data), renderer: g.renderer });
          }, function (e) { result.results.push({ backend: which, error: e.code, message: e.message }); });
        });
      });
      return chain.then(function () {
        var valid = result.results.filter(function (r) { return r.correct; }).sort(function (x, y) { return x.ms - y.ms; });
        result.best = valid.length ? valid[0].backend : null;
        if (!save) return result;
        return fingerprint().then(function (fp) {
          result.device = fp;
          storageSet(BENCH_KEY, result);
          result.saved = true;
          return result;
        }, function () { return result; });
      });
    },
    /** A última medição salva deste aparelho (ou null). */
    savedBenchmark: savedBenchmark
  };

  // ------------------------------------------------------------------ modelos de linguagem (GGUF, llama.cpp)

  function llmModel(info) {
    var sid = info.sid, waiting = {};
    listen(sid, function (ev, d) {
      if (ev === 'llm.token' && waiting[d.id]) waiting[d.id](d.text);
      else if (ev === 'stream.revoked') unlisten(sid);
    });
    /**
     * o: {prompt | messages, maxTokens, temperature, topP, topK, minP, repeatPenalty, seed, timeout, stop:[textos], onToken(t), signal,
     * json: true | JSON Schema (a resposta obedece ao esquema e volta pronta em r.json), grammar: GBNF, reuse (true: só processa o que mudou na conversa)}
     */
    function generate(o) {
      o = o || {};
      var id = 'g' + (nextGeneration++), text = '', cut = null;
      var stops = [].concat(o.stop || []).filter(Boolean);
      waiting[id] = function (piece) {
        if (cut !== null) return;
        var before = text.length;
        text += piece;
        for (var i = 0; i < stops.length; i++) {
          var at = text.indexOf(stops[i], Math.max(0, before - stops[i].length));
          if (at >= 0) {
            cut = at;
            piece = text.slice(before, at);
            call('llm.cancel', { sid: sid }).catch(function () {});
            break;
          }
        }
        if (piece && o.onToken) o.onToken(piece);
      };
      var abort = function () { call('llm.cancel', { sid: sid }).catch(function () {}); };
      if (o.signal) {
        if (o.signal.aborted) return Promise.reject(QuilError('cancelled', 'Cancelado antes de começar'));
        o.signal.addEventListener('abort', abort, { once: true });
      }
      var params = {
        sid: sid, id: id, prompt: o.prompt, messages: o.messages, maxTokens: o.maxTokens, temperature: o.temperature, topP: o.topP,
        topK: o.topK, seed: o.seed, timeout: o.timeout, minP: o.minP, repeatPenalty: o.repeatPenalty, reuse: o.reuse, grammar: o.grammar
      };
      if (o.json) {
        try { params.grammar = schemaGrammar(o.json); } catch (e) { delete waiting[id]; return Promise.reject(e); }
      }
      return call('llm.generate', params).then(function (r) {
        delete waiting[id];
        if (o.signal) o.signal.removeEventListener('abort', abort);
        if (cut !== null) { r.text = r.text.slice(0, cut); r.finishReason = 'stop'; }
        if (o.json) {
          try { r.json = JSON.parse(r.text); }
          catch (e) { throw QuilError('json_incomplete', r.finishReason === 'length' ? 'A resposta foi cortada antes de fechar o JSON: aumente maxTokens' : 'O modelo não terminou o JSON (' + r.finishReason + ')'); }
        }
        return r;
      }, function (e) { delete waiting[id]; throw e; });
    }
    return {
      sid: sid, info: info,
      generate: generate,
      /** Conversa com o modelo de conversa do próprio arquivo: chat([{role, content}], o) */
      chat: function (messages, o) { return generate(Object.assign({}, o, { messages: messages, prompt: undefined })); },
      cancel: function () { return call('llm.cancel', { sid: sid }); },
      tokenize: function (text) { return call('llm.tokenize', { sid: sid, text: String(text) }).then(function (r) { return r.tokens; }); },
      /** Vetor normalizado (Float32Array); carregue com {embeddings: true}. */
      embed: function (text) {
        return call('llm.embed', { sid: sid, text: String(text) }).then(function (r) {
          var bytes = b64ToBytes(r.b64);
          return new Float32Array(bytes.buffer, bytes.byteOffset, r.size);
        });
      },
      close: function () { return closeStream(sid); }
    };
  }

  ext.llm = {
    /** {supported, engine, maxModelBytes, recommendedThreads, models:[{path,size}]} */
    info: function () { return call('llm.info'); },
    /**
     * Cabe neste aparelho? Lê só o cabeçalho do .gguf, na hora -> {ok, verdict: 'good'|'tight'|'no', message, needBytes, availableBytes,
     * contextSize (o recomendado), maxContextSize, architecture, quantization, layers, hasChatTemplate, embeddings}.
     */
    check: function (path, o) { return call('llm.check', { path: path, scope: o && o.scope, contextSize: o && o.contextSize }); },
    /**
     * Carrega um .gguf da pasta do app. o: {scope, contextSize (2048), threads (automático), embeddings, timeout,
     * gpu: false (padrão, CPU) | true (exige GPU Vulkan; falha se não houver) | 'auto' (tenta a GPU, senão CPU),
     * gpuLayers (999 = todas)}. O resultado diz o backend usado: {backend: 'vulkan'|'cpu', gpu: {devices|reason}}.
     */
    load: function (path, o) {
      o = o || {};
      return call('llm.load', { path: path, scope: o.scope, contextSize: o.contextSize, threads: o.threads, embeddings: !!o.embeddings, timeout: o.timeout,
        gpu: o.gpu === undefined ? false : o.gpu, gpuLayers: o.gpuLayers })
        .then(llmModel);
    }
  };
