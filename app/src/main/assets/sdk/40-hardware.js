  // ============================================================ hardware: Bluetooth, USB, serial, NFC, MIDI, impressora térmica

  /** Canal de dados binários: obj.on('data', Uint8Array), obj.on('close'), obj.write(dados), obj.close(). */
  function byteChannel(sid, dataEvent, closeEvents, writeMethod) {
    var c = new Emitter();
    c.sid = sid;
    c.write = function (data) { return toBytes(data).then(function (u8) { return call(writeMethod, { sid: sid, b64: bytesToB64(u8) }); }); };
    c.close = function () { return closeStream(sid); };
    listen(sid, function (ev, d) {
      if (ev === dataEvent) c.emit('data', b64ToBytes(d.b64), d);
      else if (closeEvents.indexOf(ev) >= 0 || ev === 'stream.revoked') { unlisten(sid); c.emit('close', d); }
    });
    return c;
  }

  // ------------------------------------------------------------------ Bluetooth

  function bleConnection(r) {
    var c = new Emitter();
    c.sid = r.sid; c.services = r.services; c.device = r.device;
    var handlers = {};
    function key(s, ch) { return (s + '|' + ch).toLowerCase(); }
    function p(service, characteristic, extra) { return Object.assign({ sid: r.sid, service: service, characteristic: characteristic }, extra); }
    listen(r.sid, function (ev, d) {
      if (ev === 'bt.notify') {
        var data = b64ToBytes(d.b64);
        c.emit('notify', { service: d.service, characteristic: d.characteristic, data: data });
        var h = handlers[key(d.service, d.characteristic)]; if (h) h(data);
      } else if (ev === 'bt.disconnected' || ev === 'stream.revoked') { unlisten(r.sid); c.emit('disconnect', d); }
    });
    function full(u) { u = String(u).toLowerCase(); return u.length === 4 ? '0000' + u + '-0000-1000-8000-00805f9b34fb' : u; }
    c.read = function (service, characteristic) { return call('bluetooth.read', p(service, characteristic)).then(function (x) { return b64ToBytes(x.b64); }); };
    /** Escreve (em pedaços de até o.chunk bytes, padrão 512). */
    c.write = function (service, characteristic, data, o) {
      o = o || {};
      return toBytes(data).then(function (u8) {
        var step = o.chunk || 512, off = 0;
        function next() {
          if (off >= u8.length && u8.length) return Promise.resolve();
          var part = u8.subarray(off, off + step); off += step;
          return call('bluetooth.write', p(service, characteristic, { b64: bytesToB64(part), withResponse: o.withResponse !== false })).then(u8.length ? next : function () {});
        }
        return next();
      });
    };
    c.subscribe = function (service, characteristic, fn) {
      handlers[key(full(service), full(characteristic))] = fn;
      return call('bluetooth.subscribe', p(service, characteristic, { enable: true }));
    };
    c.unsubscribe = function (service, characteristic) {
      delete handlers[key(full(service), full(characteristic))];
      return call('bluetooth.subscribe', p(service, characteristic, { enable: false }));
    };
    c.requestMtu = function (mtu) { return call('bluetooth.mtu', { sid: r.sid, mtu: mtu }).then(function (x) { return x.mtu; }); };
    c.rssi = function () { return call('bluetooth.rssi', { sid: r.sid }).then(function (x) { return x.rssi; }); };
    c.disconnect = function () { unlisten(r.sid); return closeStream(r.sid); };
    return c;
  }

  ext.bluetooth = {
    status: function () { return call('bluetooth.status'); },
    enable: function () { return call('bluetooth.enable').then(function (r) { return r.enabled; }); },
    paired: function () { return call('bluetooth.paired').then(function (r) { return r.devices; }); },
    /** scan({mode:'le'|'classic'|'both', service, timeout}, aparelho => ...) -> {done: Promise, stop()} */
    scan: function (o, fn) {
      if (typeof o === 'function') { fn = o; o = {}; }
      return call('bluetooth.scan', o || {}).then(function (r) {
        var sid = r.sid;
        var done = new Promise(function (resolve, reject) {
          listen(sid, function (ev, d) {
            if (ev === 'bt.device') fn(d);
            else if (ev === 'bt.scanEnd') { unlisten(sid); resolve(); }
            else if (ev === 'bt.scanError') { unlisten(sid); reject(QuilError('bluetooth_error', 'Busca falhou (código ' + d.code + ')')); }
            else if (ev === 'stream.revoked') { unlisten(sid); reject(QuilError('permission_denied', 'Permissão revogada', d.permission)); }
          });
        });
        return { sid: sid, done: done, stop: function () { unlisten(sid); return closeStream(sid); } };
      });
    },
    /** BLE: connect(endereço) -> conexão com read/write/subscribe/requestMtu/rssi/disconnect e .services */
    connect: function (address, o) { return call('bluetooth.connect', Object.assign({ address: address }, o)).then(bleConnection); },
    /** Clássico (SPP): openSerial(endereço) -> canal.on('data'), write(), close() */
    openSerial: function (address, o) {
      return call('bluetooth.openSerial', Object.assign({ address: address }, o)).then(function (r) { return byteChannel(r.sid, 'bt.data', ['bt.disconnected'], 'bluetooth.serialWrite'); });
    }
  };

  // ------------------------------------------------------------------ USB e serial

  ext.usb = {
    list: function () { return call('usb.list').then(function (r) { return r.devices; }); },
    watch: function (fn) { return subscribe('usb.watch', {}, function (ev, d) { if (ev.indexOf('usb.') === 0) fn(ev.slice(4), d); }); },
    requestPermission: function (name) { return call('usb.requestPermission', { name: name }).then(function (r) { return r.granted; }); },
    /** open(nome) -> aparelho: claim(i), controlTransfer({...}), transferIn(endpoint, bytes), transferOut(endpoint, dados), close() */
    open: function (name) {
      return call('usb.open', { name: name }).then(function (r) {
        var sid = r.sid;
        return {
          sid: sid,
          claim: function (i) { return call('usb.claim', { sid: sid, interface: i }); },
          controlTransfer: function (o) {
            return maybeB64(o.data).then(function (b64) { return call('usb.controlTransfer', Object.assign({}, o, { sid: sid, data: undefined, b64: b64 })); })
              .then(function (x) { if (x.b64 !== undefined) x.data = b64ToBytes(x.b64); return x; });
          },
          transferIn: function (endpoint, length, timeout) { return call('usb.transfer', { sid: sid, endpoint: endpoint, length: length, timeout: timeout }).then(function (x) { return b64ToBytes(x.b64); }); },
          transferOut: function (endpoint, data, timeout) { return asB64(data).then(function (b64) { return call('usb.transfer', { sid: sid, endpoint: endpoint, b64: b64, timeout: timeout }); }); },
          close: function () { return closeStream(sid); }
        };
      });
    }
  };

  function crc16Modbus(u8) {
    var crc = 0xFFFF;
    for (var i = 0; i < u8.length; i++) { crc ^= u8[i]; for (var j = 0; j < 8; j++) crc = (crc & 1) ? (crc >>> 1) ^ 0xA001 : crc >>> 1; }
    return crc;
  }
  function modbusFrame(unit, fn, body) {
    var f = new Uint8Array(2 + body.length + 2); f[0] = unit; f[1] = fn; f.set(body, 2);
    var c = crc16Modbus(f.subarray(0, f.length - 2)); f[f.length - 2] = c & 255; f[f.length - 1] = c >> 8; return f;
  }
  /** Mestre Modbus RTU sobre um canal serial (USB ou Bluetooth). */
  function modbus(port, o) {
    o = o || {};
    var buffer = [], waiter = null, chain = Promise.resolve();
    port.on('data', function (d) { buffer.push.apply(buffer, d); if (waiter) waiter(); });
    function expected() {
      if (buffer.length < 2) return 0;
      if (buffer[1] & 0x80) return 5;
      if (buffer[1] <= 4) return buffer.length < 3 ? 0 : 5 + buffer[2];
      return 8;
    }
    function request(frame) {
      var run = function () {
        buffer = [];
        return new Promise(function (resolve, reject) {
          var t = setTimeout(function () { waiter = null; reject(QuilError('timeout', 'O escravo Modbus não respondeu')); }, o.timeout || 1000);
          waiter = function () {
            var n = expected();
            if (!n || buffer.length < n) return;
            clearTimeout(t); waiter = null;
            var r = Uint8Array.from(buffer.slice(0, n)), c = crc16Modbus(r.subarray(0, n - 2));
            if ((c & 255) !== r[n - 2] || (c >> 8) !== r[n - 1]) return reject(QuilError('crc_error', 'CRC inválido na resposta'));
            if (r[1] & 0x80) return reject(QuilError('modbus_exception', 'Exceção Modbus ' + r[2]));
            resolve(r);
          };
          port.write(frame).catch(function (e) { clearTimeout(t); waiter = null; reject(e); });
        });
      };
      var p = chain.then(run, run); chain = p.catch(function () {}); return p;
    }
    function u16(a, b) { return new Uint8Array([a >> 8, a & 255, b >> 8, b & 255]); }
    function registers(fn) {
      return function (unit, address, count) {
        return request(modbusFrame(unit, fn, u16(address, count))).then(function (r) {
          var out = []; for (var i = 0; i < r[2]; i += 2) out.push((r[3 + i] << 8) | r[4 + i]); return out;
        });
      };
    }
    function bits(fn) {
      return function (unit, address, count) {
        return request(modbusFrame(unit, fn, u16(address, count))).then(function (r) {
          var out = []; for (var i = 0; i < count; i++) out.push(!!(r[3 + (i >> 3)] & (1 << (i % 8)))); return out;
        });
      };
    }
    return {
      readCoils: bits(1), readDiscreteInputs: bits(2), readHoldingRegisters: registers(3), readInputRegisters: registers(4),
      writeSingleCoil: function (unit, address, on) { return request(modbusFrame(unit, 5, u16(address, on ? 0xFF00 : 0))); },
      writeSingleRegister: function (unit, address, value) { return request(modbusFrame(unit, 6, u16(address, value))); },
      writeMultipleRegisters: function (unit, address, values) {
        var body = new Uint8Array(5 + values.length * 2); body.set(u16(address, values.length)); body[4] = values.length * 2;
        values.forEach(function (v, i) { body[5 + i * 2] = v >> 8; body[6 + i * 2] = v & 255; });
        return request(modbusFrame(unit, 16, body));
      }
    };
  }

  ext.serial = {
    list: function () { return call('serial.list').then(function (r) { return r.ports; }); },
    /** open(nome, {baudRate, dataBits, stopBits, parity, dtr, rts, driver, port}) -> canal.on('data'), write(), setSignals(), close() */
    open: function (name, o) {
      return call('serial.open', Object.assign({ name: name }, o)).then(function (r) {
        var c = byteChannel(r.sid, 'serial.data', ['serial.closed'], 'serial.write');
        c.driver = r.driver;
        c.setSignals = function (s) { return call('serial.setSignals', Object.assign({ sid: r.sid }, s)); };
        /** Entrega linhas de texto terminadas em \n. */
        c.onLine = function (fn) {
          var text = '', d = new TextDecoder();
          c.on('data', function (b) { text += d.decode(b, { stream: true }); var i; while ((i = text.indexOf('\n')) >= 0) { fn(text.slice(0, i).replace(/\r$/, '')); text = text.slice(i + 1); } });
          return c;
        };
        return c;
      });
    },
    modbus: modbus,
    crc16: crc16Modbus
  };

  // ------------------------------------------------------------------ NFC

  ext.nfc = {
    status: function () { return call('nfc.status'); },
    /** read(tag => ...) enquanto o app estiver na tela -> {stop} */
    read: function (fn) { return subscribe('nfc.listen', {}, function (ev, d) { if (ev === 'nfc.tag') fn(d); }); },
    /** write([{text:'olá'} | {uri:'https://…'} | {mime, payload(base64)}]) -> grava na próxima etiqueta */
    write: function (records, o) { return call('nfc.write', Object.assign({ records: [].concat(records) }, o)); }
  };

  // ------------------------------------------------------------------ MIDI

  function isInt(v, max) { return typeof v === 'number' && v % 1 === 0 && v >= 0 && v <= max; }
  ext.midi = {
    list: function () { return call('midi.list').then(function (r) { return r.devices; }); },
    watch: function (fn) { return subscribe('midi.watch', {}, function (ev, d) { if (ev.indexOf('midi.') === 0) fn(ev.slice(5), d); }); },
    /** open(id | {bluetooth: endereço}) -> m.on('message', (bytes, ms)), m.send(bytes, delayMs), noteOn/noteOff/control, close() */
    open: function (target, o) {
      var p = typeof target === 'object' ? Object.assign({}, target, o) : Object.assign({ id: target }, o);
      return call('midi.open', p).then(function (r) {
        var m = new Emitter();
        m.sid = r.sid; m.device = r.device; m.canSend = r.canSend; m.canReceive = r.canReceive;
        listen(r.sid, function (ev, d) { if (ev === 'midi.data') m.emit('message', b64ToBytes(d.b64), d.timestamp); else if (ev === 'stream.revoked') { unlisten(r.sid); m.emit('close'); } });
        m.send = function (bytes, delayMs) { return call('midi.send', { sid: r.sid, b64: bytesToB64(Uint8Array.from(bytes)), delayMs: delayMs }); };
        // Fora da faixa, o byte viraria outra mensagem MIDI: recusa em vez de enviar lixo.
        function channelMessage(status, data, channel) {
          var c = channel === undefined || channel === null ? 0 : channel;
          if (!isInt(c, 15)) return Promise.reject(QuilError('bad_args', 'canal MIDI: inteiro de 0 a 15'));
          if (!data.every(function (v) { return isInt(v, 127); })) return Promise.reject(QuilError('bad_args', 'valores MIDI: inteiros de 0 a 127'));
          return m.send([status | c].concat(data));
        }
        m.noteOn = function (note, velocity, channel) { return channelMessage(0x90, [note, velocity === undefined ? 100 : velocity], channel); };
        m.noteOff = function (note, channel) { return channelMessage(0x80, [note, 0], channel); };
        m.control = function (cc, value, channel) { return channelMessage(0xB0, [cc, value], channel); };
        m.program = function (n, channel) { return channelMessage(0xC0, [n], channel); };
        m.close = function () { return closeStream(r.sid); };
        return m;
      });
    }
  };

  // ------------------------------------------------------------------ impressora térmica (ESC/POS)

  ext.escpos = {
    /**
     * const doc = Quil.escpos.builder().init().align('center').bold(true).line('Loja').bold(false).qr('texto').feed(3).cut();
     * Envie doc.bytes() por Quil.bluetooth.openSerial, Quil.serial.open, Quil.usb ou Quil.tcp.connect(ip, 9100).
     */
    builder: function (o) {
      o = o || {};
      var parts = [];
      function push() { parts.push(Uint8Array.from(Array.prototype.concat.apply([], Array.prototype.map.call(arguments, function (a) { return Array.isArray(a) ? a : [a]; })))); return b; }
      // Texto em CP850 (acentos do português); troque com o.codepage conforme a impressora.
      var CP850 = 'ÇüéâäàåçêëèïîìÄÅÉæÆôöòûùÿÖÜø£Ø×ƒáíóúñÑªº¿®¬½¼¡«»░▒▓│┤ÁÂÀ©╣║╗╝¢¥┐└┴┬├─┼ãÃ╚╔╩╦╠═╬¤ðÐÊËÈıÍÎÏ┘┌█▄¦Ì▀ÓßÔÒõÕµþÞÚÛÙýÝ¯´­±‗¾¶§÷¸°¨·¹³²■ ';
      function encode(s) {
        return Array.prototype.map.call(String(s), function (ch) { var c = ch.charCodeAt(0); if (c < 128) return c; var i = CP850.indexOf(ch); return i >= 0 ? 128 + i : 63; });
      }
      var b = {
        init: function () { return push([0x1B, 0x40], [0x1B, 0x74, o.codepage === undefined ? 2 : o.codepage]); },
        text: function (s) { return push(encode(s)); },
        line: function (s) { return push(encode(s === undefined ? '' : s), 10); },
        feed: function (n) { return push([0x1B, 0x64, n || 1]); },
        align: function (a) { return push([0x1B, 0x61, a === 'center' ? 1 : a === 'right' ? 2 : 0]); },
        bold: function (on) { return push([0x1B, 0x45, on ? 1 : 0]); },
        underline: function (on) { return push([0x1B, 0x2D, on ? 1 : 0]); },
        size: function (w, h) { return push([0x1D, 0x21, (((w || 1) - 1) << 4) | ((h || 1) - 1)]); },
        cut: function () { return push([0x1D, 0x56, 66, 0]); },
        drawer: function () { return push([0x1B, 0x70, 0, 25, 250]); },
        barcode: function (data, height) { var d = encode('{B' + data); return push([0x1D, 0x68, height || 80], [0x1D, 0x48, 2], [0x1D, 0x6B, 73, d.length], d); },
        qr: function (data, size) {
          var d = Array.from(enc.encode(String(data))), n = d.length + 3;
          return push([0x1D, 0x28, 0x6B, 4, 0, 49, 65, 50, 0], [0x1D, 0x28, 0x6B, 3, 0, 49, 67, size || 6], [0x1D, 0x28, 0x6B, 3, 0, 49, 69, 49],
            [0x1D, 0x28, 0x6B, n & 255, n >> 8, 49, 80, 48], d, [0x1D, 0x28, 0x6B, 3, 0, 49, 81, 48]);
        },
        /** Imagem de um <canvas> (ou ImageData) em preto e branco; largura típica 384 (58 mm) ou 576 (80 mm). */
        image: function (source) {
          var img = source.data ? source : source.getContext('2d').getImageData(0, 0, source.width, source.height);
          var wb = Math.ceil(img.width / 8), bits = new Uint8Array(wb * img.height);
          for (var y = 0; y < img.height; y++) for (var x = 0; x < img.width; x++) {
            var i = (y * img.width + x) * 4, a = img.data[i + 3];
            var lum = 0.299 * img.data[i] + 0.587 * img.data[i + 1] + 0.114 * img.data[i + 2];
            if (a > 127 && lum < 128) bits[y * wb + (x >> 3)] |= 0x80 >> (x & 7);
          }
          push([0x1D, 0x76, 0x30, 0, wb & 255, wb >> 8, img.height & 255, img.height >> 8]); parts.push(bits); return b;
        },
        raw: function (bytes) { parts.push(Uint8Array.from(bytes)); return b; },
        bytes: function () {
          var n = parts.reduce(function (s, p) { return s + p.length; }, 0), out = new Uint8Array(n), off = 0;
          parts.forEach(function (p) { out.set(p, off); off += p.length; }); return out;
        }
      };
      return b;
    }
  };
