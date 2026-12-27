// Leitor e gravador mínimos de ZIP, sem dependências (Node 18+): servem para validar o pacote .quil/.zip FINAL com as
// mesmas regras do importador do app e para montar casos de teste. Leitura: diretório central, métodos 0 (armazenado)
// e 8 (deflate), confere tamanho e CRC-32 do que realmente sai da descompressão. Sem ZIP64 e sem criptografia.
import zlib from 'node:zlib';

export class ZipError extends Error {}

const TABLE = (() => {
  const t = new Uint32Array(256);
  for (let n = 0; n < 256; n++) {
    let c = n;
    for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
    t[n] = c >>> 0;
  }
  return t;
})();

export function crc32(buf) {
  if (typeof zlib.crc32 === 'function') return zlib.crc32(buf) >>> 0;
  let c = 0xffffffff;
  for (let i = 0; i < buf.length; i++) c = TABLE[(c ^ buf[i]) & 0xff] ^ (c >>> 8);
  return (c ^ 0xffffffff) >>> 0;
}

/** Entradas do diretório central: {name, flags, method, crc, csize, usize, offset, encrypted, symlink, dir}. */
export function readZip(input) {
  const buf = Buffer.isBuffer(input) ? input : Buffer.from(input);
  if (buf.length < 22) throw new ZipError('arquivo pequeno demais para ser um zip');
  let eocd = -1;
  for (let i = buf.length - 22; i >= Math.max(0, buf.length - 22 - 65535); i--) {
    if (buf.readUInt32LE(i) === 0x06054b50) { eocd = i; break; }
  }
  if (eocd < 0) throw new ZipError('não é um zip (sem o registro de fim do diretório central)');
  const total = buf.readUInt16LE(eocd + 10);
  const cdSize = buf.readUInt32LE(eocd + 12);
  const cdOffset = buf.readUInt32LE(eocd + 16);
  if (total === 0xffff || cdSize === 0xffffffff || cdOffset === 0xffffffff) throw new ZipError('ZIP64 não é suportado pelo validador');
  if (cdOffset + cdSize > buf.length) throw new ZipError('diretório central fora do arquivo (zip cortado)');
  const entries = [];
  let p = cdOffset;
  for (let i = 0; i < total; i++) {
    if (p + 46 > buf.length || buf.readUInt32LE(p) !== 0x02014b50) throw new ZipError('diretório central corrompido');
    const versionMade = buf.readUInt16LE(p + 4);
    const flags = buf.readUInt16LE(p + 8);
    const method = buf.readUInt16LE(p + 10);
    const crc = buf.readUInt32LE(p + 16);
    const csize = buf.readUInt32LE(p + 20);
    const usize = buf.readUInt32LE(p + 24);
    const nameLen = buf.readUInt16LE(p + 28);
    const extraLen = buf.readUInt16LE(p + 30);
    const commentLen = buf.readUInt16LE(p + 32);
    const external = buf.readUInt32LE(p + 38);
    const offset = buf.readUInt32LE(p + 42);
    if (csize === 0xffffffff || usize === 0xffffffff || offset === 0xffffffff) throw new ZipError('ZIP64 não é suportado pelo validador');
    if (p + 46 + nameLen > buf.length) throw new ZipError('diretório central corrompido');
    const name = buf.toString('utf8', p + 46, p + 46 + nameLen);
    const unixMode = versionMade >> 8 === 3 ? external >>> 16 : 0;
    entries.push({
      name, flags, method, crc, csize, usize, offset, encrypted: (flags & 1) !== 0,
      symlink: (unixMode & 0o170000) === 0o120000, dir: name.endsWith('/'),
    });
    p += 46 + nameLen + extraLen + commentLen;
  }
  return entries;
}

/** Conteúdo de uma entrada, conferido (tamanho e CRC) e com a saída limitada ao tamanho declarado. */
export function readEntry(buf, e) {
  if (e.encrypted) throw new ZipError(`«${e.name}» está criptografado`);
  if (e.offset + 30 > buf.length || buf.readUInt32LE(e.offset) !== 0x04034b50) throw new ZipError(`cabeçalho local de «${e.name}» corrompido`);
  const start = e.offset + 30 + buf.readUInt16LE(e.offset + 26) + buf.readUInt16LE(e.offset + 28);
  if (start + e.csize > buf.length) throw new ZipError(`dados de «${e.name}» cortados`);
  const raw = buf.subarray(start, start + e.csize);
  let data;
  if (e.method === 0) data = raw;
  else if (e.method === 8) {
    try { data = zlib.inflateRawSync(raw, { maxOutputLength: e.usize + 1 }); } catch (err) { throw new ZipError(`«${e.name}» não descompacta (${err.code || err.message})`); }
  } else throw new ZipError(`método de compressão ${e.method} não suportado em «${e.name}»`);
  if (data.length !== e.usize) throw new ZipError(`o tamanho de «${e.name}» difere do declarado`);
  if (crc32(data) !== e.crc) throw new ZipError(`o CRC de «${e.name}» não confere (arquivo corrompido)`);
  return data;
}

/** Zip sem compressão. files: [{name, data: Buffer|string, mode?}]. `mode` 0o120777 cria um link simbólico (para testes). */
export function writeZip(files) {
  const parts = [];
  const central = [];
  let offset = 0;
  for (const f of files) {
    const name = Buffer.from(f.name, 'utf8');
    const data = Buffer.isBuffer(f.data) ? f.data : Buffer.from(f.data ?? '');
    const crc = crc32(data);
    const lh = Buffer.alloc(30);
    lh.writeUInt32LE(0x04034b50, 0); lh.writeUInt16LE(20, 4); lh.writeUInt16LE(0x800, 6); lh.writeUInt16LE(0, 8);
    lh.writeUInt16LE(0, 10); lh.writeUInt16LE(0x21, 12); lh.writeUInt32LE(crc, 14);
    lh.writeUInt32LE(data.length, 18); lh.writeUInt32LE(data.length, 22); lh.writeUInt16LE(name.length, 26);
    parts.push(lh, name, data);
    const ch = Buffer.alloc(46);
    ch.writeUInt32LE(0x02014b50, 0); ch.writeUInt16LE((3 << 8) | 20, 4); ch.writeUInt16LE(20, 6); ch.writeUInt16LE(0x800, 8);
    ch.writeUInt16LE(0, 10); ch.writeUInt16LE(0, 12); ch.writeUInt16LE(0x21, 14); ch.writeUInt32LE(crc, 16);
    ch.writeUInt32LE(data.length, 20); ch.writeUInt32LE(data.length, 24); ch.writeUInt16LE(name.length, 28);
    ch.writeUInt32LE(((f.mode ?? 0o100644) << 16) >>> 0, 38); ch.writeUInt32LE(offset, 42);
    central.push(ch, name);
    offset += 30 + name.length + data.length;
  }
  const cd = Buffer.concat(central);
  const end = Buffer.alloc(22);
  end.writeUInt32LE(0x06054b50, 0); end.writeUInt16LE(files.length, 8); end.writeUInt16LE(files.length, 10);
  end.writeUInt32LE(cd.length, 12); end.writeUInt32LE(offset, 16);
  return Buffer.concat([...parts, cd, end]);
}
