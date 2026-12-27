"""Gera ui/QIcons.kt a partir dos SVG do pacote lucide-static 1.96.0 (ISC, https://registry.npmjs.org/lucide-static/-/lucide-static-1.96.0.tgz,
sha256 55faf332b704730797ac13af8158324f35ac6e700076f9850c537d342a21ee58).  uso: python -I tools/icones/gerar.py <pasta icons do pacote>"""
import os, re, sys
import xml.etree.ElementTree as ET
NAMES = '''house gamepad-2 feather wrench settings-2 search plus ellipsis-vertical arrow-left star play pause square trash-2 refresh-cw download upload folder folder-open file cpu gauge activity
thermometer memory-stick battery-charging volume-2 volume-1 volume-x sun moon shield shield-check box terminal plug bot sparkles book-open layout-grid list layout-dashboard sliders-horizontal user users
link unlink cloud cloud-off monitor monitor-smartphone tv wifi bell info circle-help triangle-alert circle-check circle-x check x chevron-right chevron-down chevron-up undo-2 shield-alert maximize minimize hard-drive package archive
audio-lines languages accessibility rocket zap leaf scale eye eye-off history save key log-in log-out external-link smartphone app-window blocks code palette clock keyboard mouse hand camera lock trophy
joystick heart copy share-2 pencil grip arrow-up-down funnel power puzzle arrow-right clipboard-paste skip-forward skip-back timer send file-text folder-plus folder-archive scissors move bluetooth flashlight arrow-up arrow-down bell-off globe radio-tower repeat server usb nfc piano mic map-pin contact-round user-plus calendar calendar-plus compass heart-pulse footprints circle-dot stethoscope chart-column clipboard-list layers pointer image inbox network bug picture-in-picture-2 alarm-clock layout-template'''.split()
src = sys.argv[1]
root = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
out = os.path.join(root, 'app/src/main/java/com/santiovox/quilproduction/ui/QIcons.kt')
def num(v): return ('%.4f' % float(v)).rstrip('0').rstrip('.')
def round_rect(x, y, w, h, r):
    if r == 0: return f'M{num(x)} {num(y)}h{num(w)}v{num(h)}h{num(-w)}z'
    return f'M{num(x+r)} {num(y)}h{num(w-2*r)}a{num(r)} {num(r)} 0 0 1 {num(r)} {num(r)}v{num(h-2*r)}a{num(r)} {num(r)} 0 0 1 {num(-r)} {num(r)}h{num(-(w-2*r))}a{num(r)} {num(r)} 0 0 1 {num(-r)} {num(-r)}v{num(-(h-2*r))}a{num(r)} {num(r)} 0 0 1 {num(r)} {num(-r)}z'
def data(e):
    g = lambda k, d='0': float(e.get(k, d)); t = e.tag.split('}')[-1]
    if t == 'path': return e.get('d')
    if t == 'line': return f"M{num(g('x1'))} {num(g('y1'))}L{num(g('x2'))} {num(g('y2'))}"
    if t == 'circle': r = g('r'); return f"M{num(g('cx')-r)} {num(g('cy'))}a{num(r)} {num(r)} 0 1 0 {num(2*r)} 0a{num(r)} {num(r)} 0 1 0 {num(-2*r)} 0z"
    if t == 'ellipse': a, b = g('rx'), g('ry'); return f"M{num(g('cx')-a)} {num(g('cy'))}a{num(a)} {num(b)} 0 1 0 {num(2*a)} 0a{num(a)} {num(b)} 0 1 0 {num(-2*a)} 0z"
    if t == 'rect': return round_rect(g('x'), g('y'), g('width'), g('height'), float(e.get('rx', e.get('ry', '0'))))
    if t in ('polyline', 'polygon'):
        p = [num(v) for v in re.split(r'[ ,]+', e.get('points').strip())]
        return 'M' + 'L'.join(' '.join(p[i:i + 2]) for i in range(0, len(p), 2)) + ('z' if t == 'polygon' else '')
    raise SystemExit(f'elemento sem tratamento: {t}')
L = ['package com.santiovox.quilproduction.ui', '', 'import androidx.compose.ui.graphics.Color', 'import androidx.compose.ui.graphics.SolidColor', 'import androidx.compose.ui.graphics.StrokeCap', 'import androidx.compose.ui.graphics.StrokeJoin',
     'import androidx.compose.ui.graphics.vector.ImageVector', 'import androidx.compose.ui.graphics.vector.addPathNodes', 'import androidx.compose.ui.unit.dp', '',
     '/** Ícones de traço do Quil. GERADO por tools/icones/gerar.py a partir do Lucide 1.96.0 (licença ISC, em Sobre > Licenças). Não editar à mão. */', 'object QIcons {']
for n in NAMES:
    e = ET.parse(os.path.join(src, n + '.svg')).getroot()
    d = [data(x) for x in e]
    name = ''.join(p.capitalize() for p in n.split('-'))
    L.append(f'    val {name}: ImageVector by icon("{n}", ' + ', '.join('"' + x + '"' for x in d) + ')')
L += ['', '    private fun icon(name: String, vararg paths: String): Lazy<ImageVector> = lazy(LazyThreadSafetyMode.PUBLICATION) {', '        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {',
      '            paths.forEach { addPath(addPathNodes(it), stroke = SolidColor(Color.Black), strokeLineWidth = 1.9f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) }', '        }.build()', '    }', '}', '']
open(out, 'w', encoding='utf-8', newline='\n').write('\n'.join(L)); print(len(NAMES), 'ícones,', os.path.getsize(out), 'bytes')

# as janelas que não usam Compose (roteiro, câmera, realidade aumentada, flutuantes) precisam do mesmo desenho como recurso
NATIVOS = {'camera': 'camera', 'video': 'video', 'virar': 'switch-camera', 'marcar': 'map-pin-plus', 'desfazer': 'undo-2', 'concluir': 'check'}
for nome, n in NATIVOS.items():
    e = ET.parse(os.path.join(src, n + '.svg')).getroot()
    x = ['<?xml version="1.0" encoding="utf-8"?>', f'<!-- Lucide 1.96.0 (ISC), {n}: GERADO por tools/icones/gerar.py, para as janelas que não usam Compose -->',
         '<vector xmlns:android="http://schemas.android.com/apk/res/android" android:width="20dp" android:height="20dp" android:viewportWidth="24" android:viewportHeight="24">']
    x += [f'    <path android:pathData="{data(i)}" android:strokeColor="#FFFFFFFF" android:strokeWidth="2" android:strokeLineCap="round" android:strokeLineJoin="round" />' for i in e]
    open(os.path.join(root, f'app/src/main/res/drawable/ic_q_{nome}.xml'), 'w', encoding='utf-8', newline='\n').write('\n'.join(x + ['</vector>', '']))
