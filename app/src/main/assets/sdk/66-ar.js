  // ============================================================ realidade aumentada em qualquer aparelho (4.12.0)
  // Uma API só, com queda automática: ARCore (câmera nativa atrás da página) -> câmera + sensores -> 3D sem câmera.
  // Mundo em metros, Y para cima, origem onde a sessão começou; matrizes de 16 números por colunas, como WebGL e three.js.

  // Endereço completo: o SDK é injetado, e import() daqui não herda o endereço da página.
  var THREE_AT = (typeof location === 'undefined' ? '' : location.origin) + '/_quil/runtime/three/', EYE = 1.4;

  function m4mul(a, b) {
    var r = new Float32Array(16);
    for (var c = 0; c < 4; c++) for (var l = 0; l < 4; l++) r[c * 4 + l] = a[l] * b[c * 4] + a[4 + l] * b[c * 4 + 1] + a[8 + l] * b[c * 4 + 2] + a[12 + l] * b[c * 4 + 3];
    return r;
  }
  /** Inversa de uma matriz rígida (rotação + posição). */
  function m4inv(m) {
    var r = new Float32Array(16);
    for (var i = 0; i < 3; i++) for (var j = 0; j < 3; j++) r[i * 4 + j] = m[j * 4 + i];
    for (var k = 0; k < 3; k++) r[12 + k] = -(m[12] * m[k * 4] + m[13] * m[k * 4 + 1] + m[14] * m[k * 4 + 2]);
    r[15] = 1;
    return r;
  }
  function m4at(x, y, z) { return new Float32Array([1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, x, y, z, 1]); }
  function m4quat(q, p) {
    var x = q[0], y = q[1], z = q[2], w = q[3];
    return new Float32Array([1 - 2 * (y * y + z * z), 2 * (x * y + z * w), 2 * (x * z - y * w), 0, 2 * (x * y - z * w), 1 - 2 * (x * x + z * z), 2 * (y * z + x * w), 0,
      2 * (x * z + y * w), 2 * (y * z - x * w), 1 - 2 * (x * x + y * y), 0, p[0], p[1], p[2], 1]);
  }
  function quatOf(m) {
    var t = m[0] + m[5] + m[10], s;
    if (t > 0) { s = Math.sqrt(t + 1) * 2; return [(m[6] - m[9]) / s, (m[8] - m[2]) / s, (m[1] - m[4]) / s, s / 4]; }
    if (m[0] > m[5] && m[0] > m[10]) { s = Math.sqrt(1 + m[0] - m[5] - m[10]) * 2; return [s / 4, (m[4] + m[1]) / s, (m[8] + m[2]) / s, (m[6] - m[9]) / s]; }
    if (m[5] > m[10]) { s = Math.sqrt(1 + m[5] - m[0] - m[10]) * 2; return [(m[4] + m[1]) / s, s / 4, (m[9] + m[6]) / s, (m[8] - m[2]) / s]; }
    s = Math.sqrt(1 + m[10] - m[0] - m[5]) * 2; return [(m[8] + m[2]) / s, (m[9] + m[6]) / s, s / 4, (m[1] - m[4]) / s];
  }
  function quatMul(a, b) {
    return [a[3] * b[0] + a[0] * b[3] + a[1] * b[2] - a[2] * b[1], a[3] * b[1] - a[0] * b[2] + a[1] * b[3] + a[2] * b[0],
      a[3] * b[2] + a[0] * b[1] - a[1] * b[0] + a[2] * b[3], a[3] * b[3] - a[0] * b[0] - a[1] * b[1] - a[2] * b[2]];
  }
  function axis(x, y, z, a) { var s = Math.sin(a / 2); return [x * s, y * s, z * s, Math.cos(a / 2)]; }
  /** alpha, beta, gamma (graus) e o giro da tela -> orientação da câmera traseira. */
  function deviceQuat(alpha, beta, gamma, screenAngle) {
    var r = Math.PI / 180;
    var q = quatMul(quatMul(axis(0, 1, 0, alpha * r), axis(1, 0, 0, beta * r)), axis(0, 0, 1, -gamma * r));
    return quatMul(quatMul(q, axis(1, 0, 0, -Math.PI / 2)), axis(0, 0, 1, -screenAngle * r));
  }
  function perspective(tanX, tanY, near, far) {
    return new Float32Array([1 / tanX, 0, 0, 0, 0, 1 / tanY, 0, 0, 0, 0, (far + near) / (near - far), -1, 0, 0, 2 * far * near / (near - far), 0]);
  }

  var arCurrent = null;

  /**
   * Sessão de RA de baixo nível: você desenha. o = {mode: 'auto'|'arcore'|'sensors'|'3d', depth, over (true: fica por cima da página e a esconde)}.
   * -> {mode, view, projection, tracking, light, surfaces, floorY, hit(x, y), anchor(x, y), photo(canvas), stop(), on('frame'|'tracking'|'error'|'end')}
   */
  function arSession(o) {
    o = o || {};
    if (arCurrent) arCurrent.stop();
    var s = new Emitter(), want = o.mode || 'auto', sid = null, raf = 0, video = null, media = null, offs = [], stopped = false, stage, css, watch = {}, watchN = 0, info = {};
    if (['auto', 'arcore', 'sensors', '3d'].indexOf(want) < 0) return Promise.reject(new QuilError('bad_args', "mode: 'auto', 'arcore', 'sensors' ou '3d'"));
    Object.assign(s, { mode: null, view: null, projection: null, tracking: false, light: null, surfaces: [], floorY: -EYE, motion: false, canInstall: false, anchors: {} });

    stage = document.createElement('div');
    stage.className = 'quil-ar';
    stage.style.cssText = 'position:fixed;inset:0;overflow:hidden;touch-action:none;user-select:none;-webkit-user-select:none;z-index:' + (o.over ? 2147483000 : -1);
    css = document.createElement('style');
    css.textContent = 'html.quil-ar-on,html.quil-ar-on body{background:transparent!important}' +
      'html.quil-ar-over body>*:not(.quil-ar):not(.quil-ar-keep){visibility:hidden!important}.quil-ar *{box-sizing:border-box}';
    s.stage = stage;

    function mount() {
      document.head.appendChild(css);
      document.body.appendChild(stage);
      document.documentElement.classList.add('quil-ar-on');
      if (o.over) document.documentElement.classList.add('quil-ar-over');
    }
    function on(t, ev, fn, opt) { t.addEventListener(ev, fn, opt); offs.push(function () { t.removeEventListener(ev, fn, opt); }); }
    function publish(tracking) {
      if (tracking !== s.tracking) { s.tracking = tracking; s.emit('tracking', tracking); }
      s.emit('frame', s);
    }

    function openArcore() {
      return call('ar.open', { depth: !!o.depth }).then(function (r) {
        sid = r.sid; s.mode = 'arcore'; s.motion = true; s.depth = r.depth;
        listen(sid, function (ev, d) {
          if (ev === 'stream.revoked') { sid = null; s.emit('error', { code: 'permission_denied', message: 'A permissão da câmera foi retirada' }); return s.stop(); }
          if (ev === 'ar.error') return s.emit('error', d);
          if (ev === 'ar.closed') return s.stop();
          if (ev !== 'ar.frame' || stopped) return;
          if (d.v) { s.view = new Float32Array(d.v); s.projection = new Float32Array(d.p); }
          if (d.l) s.light = { color: d.l.slice(0, 3), intensity: d.l[3] };
          if (d.s) {
            s.surfaces = d.s;
            var floors = d.s.filter(function (p) { return p.kind === 'floor'; }).map(function (p) { return p.matrix[13]; });
            if (floors.length) s.floorY = Math.min.apply(null, floors);
          }
          if (d.a) Object.keys(d.a).forEach(function (k) { if (s.anchors[k]) s.anchors[k].matrix = new Float32Array(d.a[k]); });
          s.hits = d.h || {};
          if (s.view) publish(!!d.k);
        });
      });
    }

    function openSensors() {
      if (!navigator.mediaDevices || !navigator.mediaDevices.getUserMedia) return Promise.reject(new QuilError('unavailable', 'Sem câmera neste ambiente'));
      return navigator.mediaDevices.getUserMedia({ video: { facingMode: 'environment', width: { ideal: 1280 }, height: { ideal: 720 } }, audio: false }).catch(function (e) {
        throw new QuilError(e.name === 'NotAllowedError' ? 'permission_denied' : 'camera_unavailable', e.name === 'NotAllowedError' ? 'A câmera não foi permitida' : 'Câmera indisponível: ' + e.message);
      }).then(function (m) {
        media = m; s.mode = 'sensors';
        video = document.createElement('video');
        video.muted = true; video.playsInline = true; video.srcObject = m; video.setAttribute('aria-hidden', 'true');
        video.style.cssText = 'position:absolute;inset:0;width:100%;height:100%;object-fit:cover';
        stage.appendChild(video);
        var q = null, base = null;
        on(window, 'deviceorientation', function (e) {
          if (e.alpha === null && e.beta === null) return;
          s.motion = true;
          var angle = (screen.orientation && screen.orientation.angle) || 0;
          var n = deviceQuat(e.alpha || 0, e.beta || 0, e.gamma || 0, angle);
          // a sessão começa olhando para -Z, para onde o aparelho estiver virado
          if (!base) { var f = m4quat(n, [0, 0, 0]); base = axis(0, 1, 0, -Math.atan2(f[8], f[10])); }
          q = quatMul(base, n);
        });
        var fov = (info.cameraFov && info.cameraFov.long) || 66;
        loop(function () {
          var vw = video.videoWidth || 16, vh = video.videoHeight || 9, w = stage.clientWidth || 1, h = stage.clientHeight || 1;
          var tl = Math.tan(fov * Math.PI / 360), k = tl / Math.max(vw, vh), scale = Math.max(w / vw, h / vh);
          s.projection = perspective(k * w / scale, k * h / scale, 0.05, 100);
          s.view = m4inv(m4quat(q || [0, 0, 0, 1], [0, 0, 0]));
          publish(true);
        });
        return video.play().catch(function () { });
      });
    }

    function open3d() {
      s.mode = '3d'; s.orbit = { yaw: 0.6, pitch: 0.35, distance: 2, target: [0, -EYE + 0.25, -1.5], enabled: true };
      stage.style.background = o.background || 'radial-gradient(circle at 50% 35%,#3a4257,#12141b)';
      var fingers = {};
      function pts() { return Object.keys(fingers).map(function (k) { return fingers[k]; }); }
      function gap(p) { return Math.hypot(p[0].x - p[1].x, p[0].y - p[1].y); }
      on(stage, 'pointerdown', function (e) { fingers[e.pointerId] = { x: e.clientX, y: e.clientY }; });
      on(stage, 'pointermove', function (e) {
        var f = fingers[e.pointerId]; if (!f) return;
        var b = s.orbit, before = pts().length > 1 ? gap(pts()) : 0, dx = e.clientX - f.x, dy = e.clientY - f.y;
        f.x = e.clientX; f.y = e.clientY;
        if (!b.enabled) return;
        if (before) b.distance = Math.min(12, Math.max(0.3, b.distance * before / Math.max(1, gap(pts()))));
        else { b.yaw -= dx * 0.008; b.pitch = Math.min(1.5, Math.max(-0.1, b.pitch + dy * 0.008)); }
      });
      ['pointerup', 'pointercancel', 'pointerleave'].forEach(function (n) { on(stage, n, function (e) { delete fingers[e.pointerId]; }); });
      on(stage, 'wheel', function (e) { s.orbit.distance = Math.min(12, Math.max(0.3, s.orbit.distance * (e.deltaY > 0 ? 1.1 : 0.9))); }, { passive: true });
      loop(function () {
        var b = s.orbit, w = stage.clientWidth || 1, h = stage.clientHeight || 1, t = Math.tan(25 * Math.PI / 180), c = Math.cos(b.pitch);
        var m = m4quat(quatMul(axis(0, 1, 0, b.yaw), axis(1, 0, 0, -b.pitch)), [b.target[0] + Math.sin(b.yaw) * c * b.distance, b.target[1] + Math.sin(b.pitch) * b.distance, b.target[2] + Math.cos(b.yaw) * c * b.distance]);
        s.projection = perspective(w > h ? t * w / h : t, w > h ? t : t * h / w, 0.05, 100);
        s.view = m4inv(m);
        publish(true);
      });
      return Promise.resolve();
    }

    function loop(step) {
      (function tick() {
        if (stopped) return;
        raf = requestAnimationFrame(tick);
        try { step(); } catch (e) { cancelAnimationFrame(raf); s.emit('error', { code: 'script_error', message: String(e && e.message || e) }); throw e; }
      })();
    }

    /** Raio de um ponto da tela (0 a 1) no mundo: {origin, dir}. */
    s.ray = function (x, y) {
      var c = m4inv(s.view), dx = (x * 2 - 1 + s.projection[8]) / s.projection[0], dy = (1 - y * 2 + s.projection[9]) / s.projection[5], d = [0, 1, 2].map(function (i) { return c[i] * dx + c[4 + i] * dy - c[8 + i]; });
      var n = Math.hypot(d[0], d[1], d[2]);
      return { origin: [c[12], c[13], c[14]], dir: d.map(function (v) { return v / n; }) };
    };
    /** Chão estimado (sem ARCore): cruza o raio com o plano a [floorY]. */
    s.floorHit = function (r) {
      if (r.dir[1] > -0.02) return null;
      var t = (s.floorY - r.origin[1]) / r.dir[1];
      return t <= 0 || t > 15 ? null : arHit({ kind: 'floor', distance: t, estimated: true, matrix: m4at(r.origin[0] + r.dir[0] * t, s.floorY, r.origin[2] + r.dir[2] * t) });
    };
    function arHit(h) { h.matrix = new Float32Array(h.matrix); h.position = [h.matrix[12], h.matrix[13], h.matrix[14]]; h.normal = [h.matrix[4], h.matrix[5], h.matrix[6]]; return h; }

    /** O que existe naquele ponto da tela (0 a 1; padrão: o centro), do mais perto ao mais longe: [{kind, distance, position, normal, matrix, estimated?}]. */
    s.hit = function (x, y) {
      x = x === undefined ? 0.5 : x; y = y === undefined ? 0.5 : y;
      if (sid) return call('ar.hit', { sid: sid, x: x, y: y }).then(function (r) { return r.hits.map(arHit); });
      if (!s.view) return Promise.resolve([]);
      var h = s.floorHit(s.ray(x, y));
      return Promise.resolve(h ? [h] : []);
    };
    /** Prende um ponto do mundo -> {id, matrix (acompanha as correções), remove()} ou null se não há superfície ali. */
    s.anchor = function (x, y) {
      function made(id, h) { return (s.anchors[id] = { id: id, matrix: h.matrix, position: h.position, remove: function () { delete s.anchors[id]; return sid ? call('ar.drop', { sid: sid, id: id }).then(function () { }) : Promise.resolve(); } }); }
      if (sid) return call('ar.hit', { sid: sid, x: x === undefined ? 0.5 : x, y: y === undefined ? 0.5 : y, anchor: true }).then(function (r) { return r.hits[0] ? made(r.hits[0].anchor, arHit(r.hits[0])) : null; });
      return s.hit(x, y).then(function (h) { return h[0] ? made('l' + (++watchN), h[0]) : null; });
    };
    /** Mede um ponto da tela a cada quadro, sem esperar resposta: {last(): hit|null, move(x, y), stop()}. */
    s.watch = function (x, y) {
      var id = 'w' + (++watchN), p = { x: x, y: y };
      function send() { if (sid) call('ar.watch', { sid: sid, id: id, x: p.x, y: p.y }).catch(function () { }); }
      send();
      return {
        last: function () { if (!sid) return s.view ? s.floorHit(s.ray(p.x, p.y)) : null; var h = s.hits && s.hits[id] && s.hits[id][0]; return h ? arHit(Object.assign({}, h)) : null; },
        move: function (nx, ny) { p = { x: Math.min(1, Math.max(0, nx)), y: Math.min(1, Math.max(0, ny)) }; send(); },
        stop: function () { if (sid) call('ar.watch', { sid: sid, id: id, off: true }).catch(function () { }); }
      };
    };
    /** Foto da câmera com o canvas por cima -> Blob JPEG. `draw` (opcional) redesenha o canvas na hora. */
    s.photo = function (canvas, draw) {
      var w = canvas ? canvas.width : stage.clientWidth, h = canvas ? canvas.height : stage.clientHeight, out = document.createElement('canvas'), x = out.getContext('2d');
      out.width = w; out.height = h;
      var back = !sid ? Promise.resolve() : call('ar.photo', { sid: sid }).then(function (r) {
        return createImageBitmap(new Blob([b64ToBytes(r.jpeg)], { type: 'image/jpeg' })).then(function (b) { x.drawImage(b, 0, 0, w, h); });
      });
      return back.then(function () {
        if (video && video.videoWidth) {
          var k = Math.max(w / video.videoWidth, h / video.videoHeight), vw = video.videoWidth * k, vh = video.videoHeight * k;
          x.drawImage(video, (w - vw) / 2, (h - vh) / 2, vw, vh);
        } else if (!sid) { x.fillStyle = '#22262f'; x.fillRect(0, 0, w, h); }
        if (draw) draw();
        if (canvas) x.drawImage(canvas, 0, 0, w, h);
        return new Promise(function (ok, no) { out.toBlob(function (b) { b ? ok(b) : no(new QuilError('internal', 'A foto falhou')); }, 'image/jpeg', 0.92); });
      });
    };
    s.stop = function () {
      if (stopped) return Promise.resolve();
      stopped = true;
      if (arCurrent === s) arCurrent = null;
      cancelAnimationFrame(raf);
      offs.forEach(function (f) { f(); });
      if (media) media.getTracks().forEach(function (t) { t.stop(); });
      stage.remove(); css.remove();
      if (!arCurrent) document.documentElement.classList.remove('quil-ar-on', 'quil-ar-over');
      s.emit('end');
      return sid ? closeStream(sid) : Promise.resolve();
    };

    arCurrent = s;
    return call('ar.status').catch(function () { return {}; }).then(function (st) {
      info = st; s.canInstall = !!st.supported && !st.installed;
      mount();
      if (want === 'arcore') return openArcore();
      if (want === 'sensors') return openSensors();
      if (want === '3d') return open3d();
      // automático: nunca interrompe para instalar nada; sem câmera, mostra em 3D
      var first = st.supported && st.installed ? openArcore() : Promise.reject(new Error('sem ARCore'));
      return first.catch(function (e) { if (e.code === 'permission_denied' || e.code === 'cancelled') throw e; return openSensors(); }).catch(function (e) { s.why = { code: e.code, message: e.message }; return open3d(); });
    }).then(function () {
      if (stopped) throw new QuilError('cancelled', 'Outra sessão de realidade aumentada começou');
      return s;
    }, function (e) { s.stop(); throw e; });
  }

  // ------------------------------------------------------------------ cena pronta com three.js

  var SHAPES = { cube: 'BoxGeometry', sphere: 'SphereGeometry', cylinder: 'CylinderGeometry', cone: 'ConeGeometry', torus: 'TorusGeometry' };
  var LOADERS = { glb: ['GLTFLoader', 'GLTFLoader'], gltf: ['GLTFLoader', 'GLTFLoader'], obj: ['OBJLoader', 'OBJLoader'], stl: ['STLLoader', 'STLLoader'], ply: ['PLYLoader', 'PLYLoader'], fbx: ['FBXLoader', 'FBXLoader'] };

  function needThree() {
    return call('runtimes.list').then(function (r) {
      if (!r.runtimes.some(function (x) { return x.name === 'three' && x.declared; })) throw new QuilError('runtime_not_declared', 'Acrescente "runtimes": ["three"] ao manifesto do app para usar o motor 3D');
      return import(THREE_AT + 'three.module.js');
    });
  }

  /**
   * Cena com luz, sombra, gestos e modelos: {over, mode, shadows, onframe(cena, segundos)} ->
   * {THREE, scene, camera, renderer, session, add(o), items, photo(), stop(), on('tap'|'placed'|'error'|'end')}
   */
  function arScene(o) {
    o = o || {};
    var T, s, view = new Emitter(), items = [], clock, reticle, center, active = null, pointers = {}, press = null, pinch = null;
    return needThree().then(function (t) { T = t; return Promise.all([import(THREE_AT + 'jsm/environments/RoomEnvironment.js'), arSession(o)]); }).then(function (r) {
      s = r[1];
      var renderer = new T.WebGLRenderer({ alpha: true, antialias: true }), scene = new T.Scene(), camera = new T.PerspectiveCamera(), sun = new T.DirectionalLight(0xffffff, 2);
      renderer.setPixelRatio(Math.min(window.devicePixelRatio || 1, 2));
      renderer.toneMapping = T.NeutralToneMapping;
      renderer.shadowMap.enabled = o.shadows !== false;
      renderer.domElement.style.cssText = 'position:absolute;inset:0;width:100%;height:100%;touch-action:none';
      renderer.domElement.setAttribute('role', 'img');
      renderer.domElement.setAttribute('aria-label', o.label || 'Cena em realidade aumentada');
      s.stage.appendChild(renderer.domElement);
      var pm = new T.PMREMGenerator(renderer);
      scene.environment = pm.fromScene(new r[0].RoomEnvironment(), 0.04).texture;
      scene.environmentIntensity = 0.6;
      sun.position.set(1.5, 4, 1); sun.castShadow = true; sun.shadow.mapSize.set(1024, 1024); sun.shadow.radius = 4; sun.shadow.bias = -0.0005;
      var sc = sun.shadow.camera; sc.left = sc.bottom = -3; sc.right = sc.top = 3; sc.near = 0.1; sc.far = 12;
      scene.add(sun, sun.target);
      camera.matrixAutoUpdate = false;
      reticle = new T.Mesh(new T.RingGeometry(0.06, 0.075, 40).rotateX(-Math.PI / 2), new T.MeshBasicMaterial({ color: 0xffffff, opacity: 0.9, transparent: true, depthTest: false }));
      reticle.matrixAutoUpdate = false; reticle.visible = false; scene.add(reticle);
      center = s.watch(0.5, 0.5);
      clock = performance.now();
      var W = 0, H = 0;
      function draw() { renderer.render(scene, camera); }
      s.on('frame', function () {
        var w = s.stage.clientWidth, h = s.stage.clientHeight, now = performance.now(), dt = Math.min(0.1, (now - clock) / 1000);
        clock = now;
        if (w !== W || h !== H) { W = w; H = h; renderer.setSize(w, h, false); }
        camera.projectionMatrix.fromArray(s.projection); camera.projectionMatrixInverse.copy(camera.projectionMatrix).invert();
        camera.matrix.fromArray(m4inv(s.view)); camera.matrix.decompose(camera.position, camera.quaternion, camera.scale); camera.matrixWorldNeedsUpdate = true;
        if (s.light) { scene.environmentIntensity = Math.min(1.2, 0.2 + s.light.intensity); sun.intensity = Math.min(3, 0.5 + s.light.intensity * 3); }
        var waiting = items.some(function (i) { return !i.placed; }), hit = waiting ? center.last() : null;
        view.aim = hit; reticle.visible = !!hit;
        if (hit) reticle.matrix.fromArray(hit.matrix);
        items.forEach(function (i) {
          if (i.mixer) i.mixer.update(dt);
          if (i.spin && !i.held) i.object.rotation.y += i.spin * dt;
          if (i.anchor && !i.held) i.object.position.fromArray(i.anchor.matrix, 12);
        });
        if (o.onframe) o.onframe(view, dt);
        draw();
      });
      s.on('error', function (e) { view.emit('error', e); });
      s.on('end', function () { renderer.dispose(); pm.dispose(); renderer.forceContextLoss(); view.emit('end'); });

      // ---- gestos: um dedo move, dois giram e mudam o tamanho, toque escolhe ou coloca
      var ray = new T.Raycaster(), el = renderer.domElement;
      function pick(e) {
        var b = el.getBoundingClientRect(), p = { x: (e.clientX - b.left) / b.width, y: (e.clientY - b.top) / b.height };
        ray.setFromCamera(new T.Vector2(p.x * 2 - 1, 1 - p.y * 2), camera);
        var h = ray.intersectObjects(items.filter(function (i) { return i.placed && i.object.visible; }).map(function (i) { return i.object; }), true)[0], n = h && h.object;
        while (n && !n.userData.quilItem) n = n.parent;
        p.item = n ? n.userData.quilItem : null;
        return p;
      }
      function two() { var p = Object.keys(pointers).map(function (k) { return pointers[k]; }); return p.length < 2 ? null : { d: Math.hypot(p[0].x - p[1].x, p[0].y - p[1].y), a: Math.atan2(p[1].y - p[0].y, p[1].x - p[0].x) }; }
      el.addEventListener('pointerdown', function (e) {
        el.setPointerCapture(e.pointerId);
        pointers[e.pointerId] = { x: e.clientX, y: e.clientY };
        var p = pick(e), t = two();
        if (t && active && active.resizable) { pinch = { d: t.d, a: t.a, s: active.object.scale.x, r: active.object.rotation.y }; if (s.orbit) s.orbit.enabled = false; press = null; return; }
        press = { x: e.clientX, y: e.clientY, at: performance.now(), item: p.item, moved: false };
        if (p.item) { active = p.item; if (s.orbit && active.draggable) s.orbit.enabled = false; }
      });
      el.addEventListener('pointermove', function (e) {
        var f = pointers[e.pointerId]; if (!f) return;
        f.x = e.clientX; f.y = e.clientY;
        var t = two();
        if (pinch && t && active) { active.object.scale.setScalar(Math.min(20, Math.max(0.05, pinch.s * t.d / pinch.d))); active.object.rotation.y = pinch.r - (t.a - pinch.a); return; }
        if (!press) return;
        if (Math.hypot(e.clientX - press.x, e.clientY - press.y) > 10) press.moved = true;
        if (press.moved && press.item && press.item.draggable && !press.busy) {
          var it = press.item, b = el.getBoundingClientRect(), mine = press;
          mine.busy = true; it.held = true;
          s.hit((e.clientX - b.left) / b.width, (e.clientY - b.top) / b.height).then(function (h) { mine.busy = false; if (h[0] && it.held) it.object.position.fromArray(h[0].position); }, function () { mine.busy = false; });
        }
      });
      function up(e) {
        var p = press; delete pointers[e.pointerId];
        if (Object.keys(pointers).length < 2) pinch = null;
        if (!Object.keys(pointers).length) { press = null; if (s.orbit) s.orbit.enabled = true; }
        if (!p) return;
        if (p.item && p.item.held) { p.item.held = false; p.item.anchor = null; }
        if (e.type !== 'pointerup' || p.moved || performance.now() - p.at > 700) return;
        var b = el.getBoundingClientRect(), x = (e.clientX - b.left) / b.width, y = (e.clientY - b.top) / b.height;
        if (p.item) { view.emit('tap', { item: p.item, hit: null }); if (p.item.onclick) p.item.onclick(p.item); return; }
        s.hit(x, y).then(function (h) {
          view.emit('tap', { item: null, hit: h[0] || null });
          var next = items.filter(function (i) { return !i.placed; })[0];
          if (h[0] && next && o.tapToPlace !== false) next.place(h[0]);
        }).catch(function () { });
      }
      el.addEventListener('pointerup', up); el.addEventListener('pointercancel', up);

      // ---- itens
      function load(a) {
        if (a.object) return Promise.resolve({ scene: a.object, animations: a.animations || [] });
        if (a.model) {
          var url = String(a.model), ext = (a.format || url.split(/[?#]/)[0].split('.').pop()).toLowerCase(), k = LOADERS[ext];
          if (!k) return Promise.reject(new QuilError('unsupported', 'Formato 3D não reconhecido: .' + ext + ' (use glb, gltf, obj, stl, ply ou fbx; num blob: passe format)'));
          return import(THREE_AT + 'jsm/loaders/' + k[0] + '.js').then(function (m) {
            var l = new m[k[1]]();
            if (k[0] !== 'GLTFLoader') return l;
            return Promise.all([import(THREE_AT + 'jsm/loaders/DRACOLoader.js'), import(THREE_AT + 'jsm/libs/meshopt_decoder.module.js')]).then(function (x) {
              l.setDRACOLoader(new x[0].DRACOLoader().setDecoderPath(THREE_AT + 'jsm/libs/draco/gltf/')); l.setMeshoptDecoder(x[1].MeshoptDecoder); return l;
            });
          }).then(function (l) { return l.loadAsync(url); }).then(function (g) {
            if (g.isBufferGeometry) { if (!g.attributes.normal) g.computeVertexNormals(); g = new T.Mesh(g, new T.MeshStandardMaterial({ color: a.color || '#b8bfd0', roughness: 0.6, vertexColors: !!g.attributes.color })); }
            return g.scene ? g : { scene: g, animations: g.animations || [] };
          }, function (e) { throw e instanceof QuilError ? e : new QuilError('model_error', 'Não foi possível abrir ' + url + ': ' + (e && e.message || e)); });
        }
        if (a.image) return new T.TextureLoader().loadAsync(a.image).then(function (tx) {
          tx.colorSpace = T.SRGBColorSpace;
          return { scene: new T.Mesh(new T.PlaneGeometry(tx.image.width / Math.max(tx.image.width, tx.image.height), tx.image.height / Math.max(tx.image.width, tx.image.height)), new T.MeshBasicMaterial({ map: tx, side: T.DoubleSide, transparent: true })), animations: [] };
        });
        if (a.text) {
          var c = document.createElement('canvas'), x = c.getContext('2d'), font = '600 96px system-ui,sans-serif';
          x.font = font; c.width = Math.min(4096, Math.ceil(x.measureText(a.text).width) + 80); c.height = 160;
          x.font = font; x.textBaseline = 'middle'; x.textAlign = 'center'; x.fillStyle = a.background || 'rgba(16,18,26,.82)'; x.beginPath(); (x.roundRect || x.rect).call(x, 0, 0, c.width, c.height, 40); x.fill();
          x.fillStyle = a.color || '#fff'; x.fillText(a.text, c.width / 2, 84);
          var tt = new T.CanvasTexture(c); tt.colorSpace = T.SRGBColorSpace;
          return Promise.resolve({ scene: new T.Mesh(new T.PlaneGeometry(1, c.height / c.width), new T.MeshBasicMaterial({ map: tt, side: T.DoubleSide, transparent: true })), animations: [] });
        }
        var g = SHAPES[a.shape || 'cube'];
        if (!g) return Promise.reject(new QuilError('bad_args', 'shape: ' + Object.keys(SHAPES).join(', ')));
        return Promise.resolve({ scene: new T.Mesh(g === 'TorusGeometry' ? new T.TorusGeometry(0.5, 0.18, 24, 64) : g === 'BoxGeometry' ? new T.BoxGeometry(1, 1, 1) : g === 'SphereGeometry' ? new T.SphereGeometry(0.5, 48, 32) : new T[g](0.5, 0.5, 1, 48),
          new T.MeshStandardMaterial({ color: a.color || '#8b7cff', roughness: 0.45, metalness: 0.1 })), animations: [] });
      }

      Object.assign(view, {
        THREE: T, scene: scene, camera: camera, renderer: renderer, session: s, mode: s.mode, items: items,
        /**
         * {model|shape|image|text|object, size (metros, o maior lado), at: 'tap'|'center'|[x, y, z], draggable, resizable, spin, animation, shadow, onclick} -> item
         * {object, model, placed, place(hit|[x,y,z]), play(nome), animations, remove()}
         */
        add: function (a) {
          a = a || {};
          return load(a).then(function (g) {
            var holder = new T.Group(), inner = g.scene, box = new T.Box3().setFromObject(inner), size = box.getSize(new T.Vector3()), big = Math.max(size.x, size.y, size.z) || 1;
            var k = a.size ? a.size / big : a.model && big >= 0.05 && big <= 3 ? 1 : 0.4 / big, mid = box.getCenter(new T.Vector3());
            var fit = new T.Group(); fit.scale.setScalar(k); inner.position.sub(new T.Vector3(mid.x, box.min.y, mid.z)); fit.add(inner); holder.add(fit);
            inner.traverse(function (n) { if (n.isMesh) { n.castShadow = a.shadow !== false; n.receiveShadow = true; n.frustumCulled = false; } });
            if (a.shadow !== false && o.shadows !== false) {
              var ground = new T.Mesh(new T.PlaneGeometry(1, 1).rotateX(-Math.PI / 2), new T.ShadowMaterial({ opacity: 0.35 }));
              ground.scale.setScalar(Math.max(size.x, size.z, size.y) * k * 4); ground.position.y = 0.001; ground.receiveShadow = true; ground.raycast = function () { }; holder.add(ground);
            }
            var item = { object: holder, model: inner, placed: false, draggable: a.draggable !== false, resizable: a.resizable !== false, spin: a.spin === true ? 0.6 : a.spin || 0, onclick: a.onclick, animations: (g.animations || []).map(function (n) { return n.name; }) };
            holder.userData.quilItem = item; holder.visible = false; scene.add(holder); items.push(item);
            item.play = function (name) {
              var clip = typeof name === 'string' ? T.AnimationClip.findByName(g.animations, name) : g.animations[0];
              if (!clip) return false;
              item.mixer = item.mixer || new T.AnimationMixer(inner); item.mixer.stopAllAction(); item.mixer.clipAction(clip).play();
              return true;
            };
            item.place = function (h) {
              var p = Array.isArray(h) ? h : h.position, first = !item.placed;
              holder.position.fromArray(p); holder.visible = true; item.placed = true; active = item;
              if (first && !Array.isArray(h)) holder.rotation.y = Math.atan2(camera.position.x - p[0], camera.position.z - p[2]); // de frente para a pessoa
              sun.position.set(p[0] + 1.5, p[1] + 4, p[2] + 1); sun.target.position.fromArray(p);
              if (s.orbit && first) s.orbit.target = [p[0], p[1] + size.y * k / 2, p[2]];
              view.emit('placed', item);
              return item;
            };
            item.remove = function () { items.splice(items.indexOf(item), 1); scene.remove(holder); if (active === item) active = null; };
            if (a.animation && g.animations.length) item.play(a.animation);
            var at = a.at || (s.mode === '3d' ? 'center' : 'tap');
            if (Array.isArray(at)) item.place(at);
            else if (at === 'center') item.place({ position: s.mode === '3d' ? [0, s.floorY, -1.5] : [0, s.floorY, -1.5] });
            return item;
          });
        },
        /** Foto com a câmera e os objetos -> Blob JPEG. */
        photo: function () { var r = reticle.visible; return s.photo(renderer.domElement, function () { reticle.visible = false; draw(); reticle.visible = r; }); },
        stop: function () { return s.stop(); }
      });
      return view;
    });
  }

  /**
   * Vitrine completa numa linha: `await Quil.ar.show({ model: 'cadeira.glb', title: 'Cadeira', size: 0.9 })`.
   * Escolhe sozinha entre ARCore, câmera + sensores e 3D; traz instruções, foto e fechar. Resolve ao fechar: {mode, placed, photos: [Blob]}.
   */
  function arShow(o) {
    o = Object.assign({}, typeof o === 'string' ? { model: o } : o || {});
    var photos = [];
    return arScene(Object.assign({}, o, { over: true, label: o.title })).then(function (v) {
      var bar = document.createElement('div'), foot = document.createElement('div'), hint = document.createElement('p');
      var btn = 'min-width:48px;min-height:48px;padding:0 16px;border:0;border-radius:24px;background:rgba(16,18,26,.72);color:#fff;font:600 16px system-ui,sans-serif';
      bar.style.cssText = 'position:absolute;left:0;right:0;top:0;padding:12px;display:flex;gap:8px;align-items:center;pointer-events:none';
      foot.style.cssText = 'position:absolute;left:12px;right:12px;bottom:max(20px,env(safe-area-inset-bottom));display:flex;flex-direction:column;gap:14px;align-items:center;pointer-events:none';
      hint.style.cssText = 'margin:0;max-width:560px;padding:12px 18px;border-radius:18px;background:rgba(16,18,26,.72);color:#fff;font:500 16px/1.35 system-ui,sans-serif;text-align:center';
      hint.setAttribute('role', 'status');
      function button(label, name, fn, to) { var b = document.createElement('button'); b.type = 'button'; b.textContent = label; b.setAttribute('aria-label', name); b.style.cssText = btn + ';pointer-events:auto'; b.onclick = fn; (to || bar).appendChild(b); return b; }
      button('✕', 'Fechar', function () { v.stop(); });
      foot.appendChild(hint);
      if (o.title) { var t = document.createElement('strong'); t.textContent = o.title; t.style.cssText = 'flex:1;min-width:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;color:#fff;font:600 17px system-ui,sans-serif;text-shadow:0 1px 4px #000'; bar.appendChild(t); }
      if (o.photo !== false) button('Foto', 'Tirar foto', function () { v.photo().then(function (b) { photos.push(b); say('Foto tirada.', 1800); if (o.onphoto) o.onphoto(b); }, function (e) { say(e.message, 4000); }); }, foot);
      v.session.stage.appendChild(bar); v.session.stage.appendChild(foot);
      var held = 0;
      function say(text, ms) { if (hint.textContent !== text) hint.textContent = text; hint.hidden = !text; held = ms ? performance.now() + ms : held; }
      v.on('error', function (e) { say(e.message, 6000); });
      v.session.on('frame', function () {
        if (performance.now() < held) return;
        var it = v.items[0];
        say(!it ? 'Carregando o modelo…' : v.mode === '3d' ? 'Sem câmera: vista em 3D. Arraste para girar e use dois dedos para aproximar.' : !v.session.tracking ? 'Mova o aparelho devagar.' : it.placed ? (performance.now() - it.at < 6000 ? 'Arraste para mover. Dois dedos giram e mudam o tamanho.' : '') : v.aim ? 'Toque no chão para colocar.' : 'Aponte para o chão.');
      });
      v.on('placed', function (i) { i.at = i.at || performance.now(); });
      var done = new Promise(function (ok) { v.on('end', function () { ok({ mode: v.mode, placed: v.items.some(function (i) { return i.placed; }), photos: photos }); }); });
      return Promise.all((o.items || [o]).map(function (i) { return v.add(i); })).then(function () { if (o.onready) o.onready(v); return done; }, function (e) { v.stop(); throw e; });
    });
  }

  Object.assign(ext.ar, { session: arSession, scene: arScene, show: arShow });

  // ------------------------------------------------------------------ WebXR (`immersive-ar`) sobre a mesma sessão
  // O WebView do Android não traz WebXR. Com isto, o código padrão (three.js ARButton, hit-test, dom-overlay, âncoras) funciona sem mudar nada.

  (function () {
    if (typeof EventTarget !== 'function' || !window.isSecureContext) return;
    function put(name, v) { try { Object.defineProperty(window, name, { value: v, configurable: true, writable: true }); } catch (e) { } }
    function pt(x, y, z, w) { return { x: x, y: y, z: z, w: w === undefined ? 1 : w }; }
    class RigidTransform {
      constructor(p, q) {
        p = p || {}; q = q || { x: 0, y: 0, z: 0, w: 1 };
        var n = Math.hypot(q.x || 0, q.y || 0, q.z || 0, q.w === undefined ? 1 : q.w) || 1;
        this.position = pt(p.x || 0, p.y || 0, p.z || 0);
        this.orientation = pt((q.x || 0) / n, (q.y || 0) / n, (q.z || 0) / n, (q.w === undefined ? 1 : q.w) / n);
        var o = this.orientation;
        this.matrix = m4quat([o.x, o.y, o.z, o.w], [this.position.x, this.position.y, this.position.z]);
      }
      get inverse() { return rigid(m4inv(this.matrix)); }
    }
    function rigid(m) { var q = quatOf(m), r = new RigidTransform({ x: m[12], y: m[13], z: m[14] }, { x: q[0], y: q[1], z: q[2], w: q[3] }); r.matrix = new Float32Array(m); return r; }
    class Space extends EventTarget { constructor(at) { super(); this._at = at; } }
    class ReferenceSpace extends Space { getOffsetReferenceSpace(t) { var b = this; return new ReferenceSpace(function () { return m4mul(b._at(), t.matrix); }); } }
    class WebGLLayer {
      constructor(session, gl, o) {
        var el = session._s.stage, r = Math.min(window.devicePixelRatio || 1, 2) * ((o && o.framebufferScaleFactor) || 1);
        this._gl = gl; this.antialias = true; this.ignoreDepthValues = false; this.fixedFoveation = 0; this.framebuffer = null;
        this.framebufferWidth = Math.max(1, Math.round(el.clientWidth * r)); this.framebufferHeight = Math.max(1, Math.round(el.clientHeight * r));
      }
      getViewport() { return { x: 0, y: 0, width: this._gl.drawingBufferWidth, height: this._gl.drawingBufferHeight }; }
      static getNativeFramebufferScaleFactor() { return 1; }
    }
    class Frame {
      constructor(session) { this.session = session; this.predictedDisplayTime = performance.now(); this.trackedAnchors = session._anchors; }
      getViewerPose(base) {
        var s = this.session._s; if (!s.view || !s.tracking) return null;
        var t = rigid(m4mul(m4inv(base._at()), m4inv(s.view)));
        return { transform: t, emulatedPosition: s.mode !== 'arcore', views: [{ eye: 'none', projectionMatrix: s.projection, transform: t, recommendedViewportScale: null, requestViewportScale: function () { } }] };
      }
      getPose(space, base) { var m = space._at(); return m ? { transform: rigid(m4mul(m4inv(base._at()), m)), emulatedPosition: this.session._s.mode !== 'arcore' } : null; }
      getHitTestResults(src) { var h = src._hit(); return h ? [result(this.session, h)] : []; }
      getHitTestResultsForTransientInput(src) { var me = this, i = this.session.inputSources[0], h = i && src._hit(); return i ? [{ inputSource: i, results: h ? [result(me.session, h)] : [] }] : []; }
      createAnchor(pose, space) { return Promise.resolve(anchor(this.session, m4mul(space._at(), pose.matrix))); }
      getLightEstimate() { return null; }
    }
    function anchor(session, m, real) {
      var a = { anchorSpace: new Space(function () { return real ? real.matrix : m; }), delete: function () { session._anchors.delete(a); if (real) real.remove(); }, requestPersistentHandle: function () { return Promise.reject(new DOMException('Sem âncoras persistentes', 'NotSupportedError')); } };
      session._anchors.add(a);
      return a;
    }
    function result(session, h) {
      return {
        getPose: function (base) { return { transform: rigid(m4mul(m4inv(base._at()), h.matrix)), emulatedPosition: false }; },
        createAnchor: function () { return h.at ? session._s.anchor(h.at[0], h.at[1]).then(function (a) { return anchor(session, h.matrix, a); }) : Promise.resolve(anchor(session, h.matrix)); }
      };
    }
    class Session extends EventTarget {
      constructor(s, o) {
        super();
        var me = this, dom = o.domOverlay && o.domOverlay.root, press = null;
        Object.assign(this, { _s: s, _q: [], _n: 0, _anchors: new Set(), _ended: false, inputSources: [], environmentBlendMode: 'alpha-blend', interactionMode: 'screen-space', visibilityState: 'visible', isSystemKeyboardSupported: false,
          enabledFeatures: ['viewer', 'local', 'local-floor', 'hit-test', 'anchors'].concat(dom ? ['dom-overlay'] : []), renderState: { depthNear: 0.1, depthFar: 1000, inlineVerticalFieldOfView: null, baseLayer: null } });
        if (dom) { this.domOverlayState = { type: 'screen' }; this._dom = dom; dom.classList.add('quil-ar-keep'); this._domCss = dom.style.cssText; if (!dom.isConnected) document.body.appendChild(dom); dom.style.cssText += ';position:fixed;inset:0;z-index:2147483001;background:transparent;visibility:visible'; }
        s.on('frame', function () {
          var q = me._q; me._q = [];
          var f = new Frame(me), t = performance.now();
          q.forEach(function (x) { try { x.fn(t, f); } catch (e) { setTimeout(function () { throw e; }); } });
        });
        s.on('end', function () { me._finish(); });
        function fire(type, src) { var e = new Event(type); e.frame = new Frame(me); e.inputSource = src; me.dispatchEvent(e); if (typeof me['on' + type] === 'function') me['on' + type](e); }
        function change(added, removed) { var e = new Event('inputsourceschange'); e.session = me; e.added = added; e.removed = removed; me.dispatchEvent(e); }
        var target = dom || s.stage;
        function down(e) {
          if (press) return;
          if (dom) { var b = new Event('beforexrselect', { bubbles: true, cancelable: true }); if (!e.target.dispatchEvent(b)) return; }
          var p = { x: e.clientX / innerWidth, y: e.clientY / innerHeight };
          press = { id: e.pointerId, p: p, src: { handedness: 'none', targetRayMode: 'screen', profiles: ['generic-touchscreen'], gripSpace: null, gamepad: null, hand: null, targetRaySpace: new Space(function () { return rayAt(s, press ? press.p : p); }) } };
          me._touch = p; me.inputSources = [press.src]; change([press.src], []); fire('selectstart', press.src);
        }
        function move(e) { if (press && e.pointerId === press.id) { press.p = me._touch = { x: e.clientX / innerWidth, y: e.clientY / innerHeight }; } }
        function up(e) {
          if (!press || e.pointerId !== press.id) return;
          var src = press.src;
          if (e.type === 'pointerup') fire('select', src);
          fire('selectend', src); me.inputSources = []; press = null; change([], [src]);
        }
        this._off = [['pointerdown', down], ['pointermove', move], ['pointerup', up], ['pointercancel', up]].map(function (x) { target.addEventListener(x[0], x[1]); return function () { target.removeEventListener(x[0], x[1]); }; });
      }
      updateRenderState(st) {
        Object.assign(this.renderState, st || {});
        var c = st && st.baseLayer && st.baseLayer._gl.canvas;
        if (!c || this._canvas === c) return;
        this._canvas = c; this._back = { css: c.style.cssText, parent: c.parentNode, next: c.nextSibling };
        c.width = st.baseLayer.framebufferWidth; c.height = st.baseLayer.framebufferHeight;
        this._s.stage.appendChild(c);
        c.style.cssText = 'position:absolute;inset:0;width:100%;height:100%;display:block;background:transparent';
      }
      requestReferenceSpace(type) {
        var s = this._s;
        if (type === 'viewer') return Promise.resolve(new ReferenceSpace(function () { return m4inv(s.view); }));
        if (type === 'local' || type === 'unbounded') return Promise.resolve(new ReferenceSpace(function () { return m4at(0, 0, 0); }));
        if (type === 'local-floor') return Promise.resolve(new ReferenceSpace(function () { return m4at(0, s.floorY, 0); }));
        return Promise.reject(new DOMException('Espaço não oferecido: ' + type, 'NotSupportedError'));
      }
      requestAnimationFrame(fn) { this._q.push({ id: ++this._n, fn: fn }); return this._n; }
      cancelAnimationFrame(id) { this._q = this._q.filter(function (x) { return x.id !== id; }); }
      requestHitTestSource(o) {
        var s = this._s, w = s.watch(0.5, 0.5), viewer = !o || !o.space || o.space instanceof ReferenceSpace;
        return Promise.resolve({
          _hit: function () { if (!s.view) return null; var h = viewer ? w.last() : s.floorHit(rayOf(o.space._at())); if (h && viewer) h.at = [0.5, 0.5]; return h; },
          cancel: function () { w.stop(); }
        });
      }
      requestHitTestSourceForTransientInput() {
        var me = this, s = this._s, w = null, last = null;
        return Promise.resolve({
          _hit: function () {
            var p = me._touch; if (!p) return null;
            if (!w) w = s.watch(p.x, p.y); else if (last !== p) w.move(p.x, p.y);
            last = p; var h = w.last(); if (h) h.at = [p.x, p.y]; return h;
          },
          cancel: function () { if (w) w.stop(); }
        });
      }
      requestLightProbe() { return Promise.reject(new DOMException('Sem sonda de luz', 'NotSupportedError')); }
      updateTargetFrameRate() { return Promise.resolve(); }
      end() { this._s.stop(); return Promise.resolve(); }
      _finish() {
        if (this._ended) return;
        this._ended = true; this._off.forEach(function (f) { f(); });
        var c = this._canvas, b = this._back;
        if (c) { c.style.cssText = b.css; if (b.parent) b.parent.insertBefore(c, b.next && b.next.parentNode === b.parent ? b.next : null); else c.remove(); }
        if (this._dom) { this._dom.style.cssText = this._domCss; this._dom.classList.remove('quil-ar-keep'); }
        xr._session = null;
        var e = new Event('end'); e.session = this; this.dispatchEvent(e); if (typeof this.onend === 'function') this.onend(e);
      }
    }
    function rayAt(s, p) { return lookAlong(s.ray(p.x, p.y)); }
    /** Matriz de um raio: origem na posição e -Z na direção. */
    function lookAlong(r) {
      var z = r.dir.map(function (v) { return -v; }), up = Math.abs(z[1]) > 0.99 ? [1, 0, 0] : [0, 1, 0];
      var x = [up[1] * z[2] - up[2] * z[1], up[2] * z[0] - up[0] * z[2], up[0] * z[1] - up[1] * z[0]], n = Math.hypot(x[0], x[1], x[2]);
      x = x.map(function (v) { return v / n; });
      return new Float32Array([x[0], x[1], x[2], 0, z[1] * x[2] - z[2] * x[1], z[2] * x[0] - z[0] * x[2], z[0] * x[1] - z[1] * x[0], 0, z[0], z[1], z[2], 0, r.origin[0], r.origin[1], r.origin[2], 1]);
    }
    function rayOf(m) { return { origin: [m[12], m[13], m[14]], dir: [-m[8], -m[9], -m[10]] }; }
    class System extends EventTarget {
      isSessionSupported(mode) { return mode !== 'immersive-ar' ? Promise.resolve(false) : call('ar.status').then(function (r) { return !!r.declared; }, function () { return false; }); }
      requestSession(mode, o) {
        var me = this; o = o || {};
        if (mode !== 'immersive-ar') return Promise.reject(new DOMException('O Quil oferece só immersive-ar', 'NotSupportedError'));
        var no = (o.requiredFeatures || []).filter(function (f) { return ['viewer', 'local', 'local-floor', 'unbounded', 'hit-test', 'anchors', 'dom-overlay'].indexOf(f) < 0; });
        if (no.length) return Promise.reject(new DOMException('Recursos não oferecidos: ' + no.join(', '), 'NotSupportedError'));
        if (me._session) return Promise.reject(new DOMException('Já há uma sessão aberta', 'InvalidStateError'));
        me._session = true;
        return arSession({ over: true }).then(function (s) { return (me._session = new Session(s, o)); }, function (e) { me._session = null; throw new DOMException(e.message, e.code === 'permission_denied' ? 'NotAllowedError' : 'NotSupportedError'); });
      }
    }
    var xr = new System();
    try { Object.defineProperty(navigator, 'xr', { value: xr, configurable: true }); } catch (e) { return; }
    put('XRSystem', System); put('XRSession', Session); put('XRFrame', Frame); put('XRSpace', Space); put('XRReferenceSpace', ReferenceSpace); put('XRRigidTransform', RigidTransform); put('XRWebGLLayer', WebGLLayer);
    [window.WebGLRenderingContext, window.WebGL2RenderingContext].forEach(function (g) { if (g && !g.prototype.makeXRCompatible) g.prototype.makeXRCompatible = function () { return Promise.resolve(); }; });
  })();

