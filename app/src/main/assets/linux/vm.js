// Liga a máquina virtual (v86) ao disco, ao agente e à rede do Linux do Quil.

import { AgentClient } from './agent.js';
import { DNS_HOST, WISP_URL } from './network.js';

// o sistema inicial é o do Quil (tools/linux/guest/init), que monta /dev/sda direto.
// mitigations=off: máquina de um dono só (cada app tem a sua); as defesas contra Spectre só custariam velocidade.
export const CMDLINE = 'console=ttyS0 quiet loglevel=4 mitigations=off tsc=reliable random.trust_cpu=on';

/**
 * @param V86 classe do emulador
 * @param options {wasm(imports)=>Promise<exports>, bios, vgaBios, kernel, initrd (ArrayBuffer), disk, memoryMb,
 *   network (bool), onConsole(Uint8Array)}
 */
export function createVm(V86, options) {
    const config = {
        wasm_fn: options.wasm,
        memory_size: options.memoryMb * 1024 * 1024,
        vga_memory_size: 2 * 1024 * 1024,
        bios: { buffer: options.bios },
        vga_bios: { buffer: options.vgaBios },
        bzimage: { buffer: options.kernel },
        initrd: { buffer: options.initrd },
        cmdline: CMDLINE,
        hda: options.disk,
        filesystem: {},
        uart1: true,
        autostart: true,
        disable_keyboard: true,
        disable_mouse: true,
        disable_speaker: true,
        acpi: false,
    };
    if (options.dataDisk) config.hdb = options.dataDisk;
    if (options.network) {
        config.net_device = { type: 'virtio', relay_url: WISP_URL, dns_method: 'doh', doh_server: DNS_HOST };
    }
    const emulator = new V86(config);
    const agent = new AgentClient(bytes => emulator.serial_send_bytes(1, bytes));
    emulator.add_listener('serial1-output-byte', byte => agent.receiveByte(byte));

    // console (ttyS0): junta os bytes e entrega em lotes
    let pending = [];
    let scheduled = false;
    emulator.add_listener('serial0-output-byte', byte => {
        pending.push(byte);
        if (!scheduled) {
            scheduled = true;
            setTimeout(() => {
                scheduled = false;
                const out = Uint8Array.from(pending);
                pending = [];
                options.onConsole?.(out);
            }, 15);
        }
    });

    const encoder = new TextEncoder();
    const decoder = new TextDecoder();
    let sequence = 0;

    /** Roda um programa (sem shell) e junta a saída. */
    async function run(argv, timeout = 120000) {
        const parts = [[], []];
        const task = agent.exec({ argv, timeout }, (stream, data) => parts[stream - 1].push(data));
        const exit = await task.done;
        return { code: exit.code, stdout: decoder.decode(join(parts[0])), stderr: decoder.decode(join(parts[1])), timedOut: exit.timedOut };
    }

    async function checked(argv, what, timeout) {
        const r = await run(argv, timeout);
        if (r.code !== 0) {
            const e = new Error(`${what}: ${r.stderr.trim().slice(-400) || 'código ' + r.code}`);
            e.code = r.timedOut ? 'timeout' : 'io_error';
            throw e;
        }
        return r;
    }

    return {
        emulator,
        agent,
        run,
        consoleSend: data => emulator.serial_send_bytes(0, typeof data === 'string' ? encoder.encode(data) : data),
        /** Grava um arquivo no Linux passando pela pasta compartilhada (/mnt/quil). */
        async writeFile(path, bytes) {
            const name = `t${Date.now().toString(36)}-${++sequence}`;
            await emulator.create_file(name, bytes);
            await checked(['/bin/sh', '-c', 'mkdir -p -- "$(dirname -- "$2")" && cat -- "$1" > "$2"; s=$?; rm -f -- "$1"; exit $s',
                'sh', `/mnt/quil/${name}`, path], 'gravar ' + path);
            return { bytes: bytes.length };
        },
        async readFile(path, maxBytes = 64 * 1024 * 1024) {
            const name = `t${Date.now().toString(36)}-${++sequence}`;
            const size = Number((await checked(['stat', '-L', '-c', '%s', '--', path], 'ler ' + path)).stdout.trim());
            if (size > maxBytes) {
                const e = new Error(`arquivo com ${size} bytes (limite ${maxBytes})`);
                e.code = 'too_large';
                throw e;
            }
            await checked(['cp', '-L', '--', path, `/mnt/quil/${name}`], 'ler ' + path);
            try {
                return size ? await emulator.read_file(name) : new Uint8Array(0);
            } finally {
                await run(['rm', '-f', '--', `/mnt/quil/${name}`]);
            }
        },
        /** Desliga pelo próprio Linux (desmonta os discos) e espera a máquina parar. */
        async powerOff(timeout = 20000) {
            const done = new Promise(resolve => {
                let tail = '';
                const listener = byte => {
                    tail = (tail + String.fromCharCode(byte)).slice(-60);
                    if (/Power down|System halted|reboot: /.test(tail)) { emulator.remove_listener('serial0-output-byte', listener); resolve(true); }
                };
                emulator.add_listener('serial0-output-byte', listener);
                setTimeout(() => resolve(false), timeout);
            });
            await Promise.race([agent.request('poweroff'), new Promise(r => setTimeout(r, 5000))]).catch(() => {});
            return done;
        },
        async destroy() {
            agent.fail('a máquina virtual foi encerrada');
            await emulator.destroy();
        },
    };
}

function join(parts) {
    const out = new Uint8Array(parts.reduce((n, p) => n + p.length, 0));
    let at = 0;
    for (const p of parts) { out.set(p, at); at += p.length; }
    return out;
}
