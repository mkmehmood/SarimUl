#!/usr/bin/env python3
"""Regenerates shared/.../ui/components/SarimIcons.kt from the web app's inline SVG icons.

Usage: python3 scripts/port_web_icons.py /path/to/Sarim-web-checkout

The web app (mkmehmood/Sarim) is the source of truth for the icon artwork. Each SVG is located by a
stable fragment of its markup (NAMES below), parsed into path layers (rect/circle are converted to
paths) and emitted as Kotlin data that SarimIcon() draws with the Android theme palette.
"""
import glob, hashlib, json, os, re, sys
import xml.etree.ElementTree as ET

WEB = sys.argv[1] if len(sys.argv) > 1 else '../Sarim'
OUT = os.path.join(os.path.dirname(__file__), '..', 'shared', 'src', 'jvmShared', 'kotlin',
                   'com', 'example', 'ui', 'components', 'SarimIcons.kt')

# md5(whitespace-collapsed svg)[:8] -> Kotlin name
NAMES = {
 'b0c962b1':'Overview','bdaa0df7':'Production','76d09420':'Sales','a0396f51':'Calculator','e159f5de':'Factory',
 'd75e4a02':'Payments','0f178c97':'RepSales','b0dc3ba1':'Approvals','c354264b':'DailyLedger','1187e431':'StockTransfer',
 'adb742e4':'PaymentTransfer','4a284621':'AddEntity','cc87190b':'RawMaterial','70e1810d':'FormulaStore','679090cf':'Settings',
 '765bf79e':'Logout','ee3be1c3':'SyncData','c0de9947':'Backup','b30b143c':'RecycleBin','fe1f127a':'DbStructure',
 '1d0afd32':'Theme','f738267a':'Sound','7c73ba9d':'Desktop','47ede09f':'Fingerprint','93ccb7a9':'AppAccounts',
 'de05fe90':'StoreManager','322e1d41':'CloseYear','4afbce76':'Camera','738f9e87':'Locate','366cf6ca':'Pin',
 '1eee9f1b':'Close','26db53eb':'Grid','9e249bd6':'Torch','192c9142':'Gallery','f8a82cfe':'FlipCamera',
 '1866e717':'Document','f8e645c5':'AddPerson','1e945bee':'Calendar','3861a90d':'Refresh','9bcb1921':'TrashOutline',
 '73df48c8':'Restore','0efbba9f':'BackupToPhone','5a488dc2':'RestoreFromPhone','64301ca1':'Eye','e3ce49c0':'Return',
 '58e75dd0':'WarningAmber','adf47183':'WarningRed','72632a5c':'Warning','5b30003d':'Hourglass','2942f04e':'Database',
 'cfc17ae2':'YearClosed','01edcd4d':'Wallet','552ed83a':'Mail','a4165c04':'Lock','7ab054c6':'EyeOff','e0680571':'Secure',
 'e9364adf':'Share','91413214':'Receipt','1cee039b':'More','14f09b98':'ChevronLeft','217fe2aa':'ChevronRight','adf7ab1a':'ChevronDown',
 'ed5352d3':'CalendarOutline','dc36fb91':'CameraOutline','2fe0e653':'Trash','c17a6cf4':'Edit','226fb11a':'Cash',
 '170bfe6a':'CheckCircle','4879f6ef':'Check','91c19c06':'Settled','29c8895f':'Outstanding','ef132a08':'ShareImage',
 '6d69c068':'ShareText','0793e78a':'ShareNode','7a2a34ac':'Person','d3b3d28e':'ToastInfo','48a8efb6':'ToastWarning',
 'e0c017fe':'ToastError','d235a468':'ToastSuccess','35b8ecfe':'Back','8b73bfe8':'PersonOutline','0e852347':'Phone',
 'eb855b41':'Package','b1a5ac14':'FormulaCorrection','063d7d54':'FormulaBatching','b28004d0':'FormulaFlask','4b320ee8':'Plus',
 'beebf558':'Haptics','3f5d8e7d':'Vibrate','f3e5020d':'ChevronUp','8397be14':'Waveform','4ff869a4':'Volume',
 '219b3332':'CalendarDanger','12d81c79':'LogoutDialog','db3aedea':'Avatar','f691175f':'AddPhoto','fa19f83d':'PhoneRing',
 '995ddb40':'WalletOutline','5c46b376':'AvatarGreen','77572eb8':'AvatarRep','1e7dfc71':'AttachPhoto','1a87e103':'Pdf',
}
ROLES = {'var(--accent)':'ACCENT','var(--accent-emerald)':'ACCENT','var(--success)':'ACCENT','var(--accent-gold)':'GOLD',
         'var(--danger)':'DANGER','var(--warning)':'WARNING','currentColor':'CURRENT','var(--glass-border)':'MUTED','none':None}

def role(c):
    c = c.strip()
    if c in ROLES: return ROLES[c]
    if c.startswith('#'): return 'WARNING'  # the only literal colour in the set is the amber #f59e0b
    return 'CURRENT'

def rect_path(x, y, w, h, rx):
    if rx <= 0: return f'M{x:g} {y:g}H{x+w:g}V{y+h:g}H{x:g}Z'
    r = min(rx, w/2, h/2)
    return (f'M{x+r:g} {y:g}H{x+w-r:g}A{r:g} {r:g} 0 0 1 {x+w:g} {y+r:g}V{y+h-r:g}A{r:g} {r:g} 0 0 1 {x+w-r:g} {y+h:g}'
            f'H{x+r:g}A{r:g} {r:g} 0 0 1 {x:g} {y+h-r:g}V{y+r:g}A{r:g} {r:g} 0 0 1 {x+r:g} {y:g}Z')

def circ_path(cx, cy, r):
    return f'M{cx-r:g} {cy:g}A{r:g} {r:g} 0 1 0 {cx+r:g} {cy:g}A{r:g} {r:g} 0 1 0 {cx-r:g} {cy:g}Z'

def collect():
    files = ['index.html'] + glob.glob(f'{WEB}/screens/*.html') + glob.glob(f'{WEB}/modules/*.js')
    files = [f if f.startswith(WEB) else os.path.join(WEB, f) for f in files]
    found = {}
    for f in files:
        s = open(f, errors='ignore').read()
        for m in re.finditer(r'<svg\b[^>]*>.*?</svg>', s, re.S):
            key = re.sub(r'\s+', ' ', m.group(0))
            found.setdefault(hashlib.md5(key.encode()).hexdigest()[:8], key)
    return found

def parse(svg):
    root = ET.fromstring(svg.replace('xmlns="http://www.w3.org/2000/svg"', '').replace('&middot;', '·').replace('&amp;', '&'))
    grid = float(root.get('viewBox').split()[2])
    base = {k: v for k, v in root.attrib.items() if k in ('fill', 'stroke', 'stroke-width', 'stroke-linecap', 'stroke-linejoin')}
    shapes = []
    def walk(el, inh):
        for ch in el:
            tag = ch.tag.split('}')[-1]
            a = {**inh, **{k: v for k, v in ch.attrib.items() if k in
                 ('fill', 'stroke', 'stroke-width', 'stroke-linecap', 'stroke-linejoin', 'opacity', 'fill-opacity', 'stroke-opacity')}}
            if tag == 'g': walk(ch, a); continue
            if tag == 'path': d = ch.get('d')
            elif tag == 'rect': d = rect_path(float(ch.get('x', 0)), float(ch.get('y', 0)), float(ch.get('width')), float(ch.get('height')), float(ch.get('rx', 0)))
            elif tag == 'circle': d = circ_path(float(ch.get('cx')), float(ch.get('cy')), float(ch.get('r')))
            elif tag == 'line': d = f"M{ch.get('x1')} {ch.get('y1')}L{ch.get('x2')} {ch.get('y2')}"
            else: continue
            fill = role(a['fill']) if 'fill' in a else None
            stroke = role(a['stroke']) if 'stroke' in a else None
            if 'fill' not in a and 'stroke' not in a: fill = 'CURRENT'
            shapes.append(dict(d=re.sub(r'\s+', ' ', d.strip()), fill=fill, stroke=stroke, sw=float(a.get('stroke-width', 1)),
                               cap=a.get('stroke-linecap', 'butt'), join=a.get('stroke-linejoin', 'miter'),
                               op=float(a.get('opacity', 1)), fo=float(a.get('fill-opacity', 1))))
    walk(root, base)
    return grid, shapes

CAP = {'butt': 'StrokeCap.Butt', 'round': 'StrokeCap.Round', 'square': 'StrokeCap.Square'}
JOIN = {'miter': 'StrokeJoin.Miter', 'round': 'StrokeJoin.Round', 'bevel': 'StrokeJoin.Bevel'}
def kr(r): return 'null' if r is None else f'IconRole.{r}'

def main():
    found = collect()
    missing = [h for h in NAMES if h not in found]
    if missing: sys.exit(f'icons not found in web checkout (web icon changed?): {missing}')
    body, names = [], []
    for h, n in NAMES.items():
        grid, shapes = parse(found[h]); names.append(n)
        body.append(f'  val {n} = icon("{n}", {grid:g}f,')
        for s in shapes:
            args = [f'"{s["d"]}"']
            if s['fill']: args.append('fill = ' + kr(s['fill']))
            if s['stroke']: args.append('stroke = ' + kr(s['stroke']))
            if s['sw'] != 1: args.append(f'sw = {s["sw"]:g}f')
            if s['cap'] != 'butt': args.append('cap = ' + CAP[s['cap']])
            if s['join'] != 'miter': args.append('join = ' + JOIN[s['join']])
            if s['op'] != 1: args.append(f'alpha = {s["op"]:g}f')
            if s['fo'] != 1: args.append(f'fillAlpha = {s["fo"]:g}f')
            body.append('    sh(' + ', '.join(args) + '),')
        body.append('  )')
    tpl = open(os.path.join(os.path.dirname(__file__), 'SarimIcons.kt.tpl')).read()
    out = tpl.replace('//@@ICONS@@', '\n'.join(body)).replace('//@@ALL@@', ',\n    '.join(names))
    open(OUT, 'w').write(out)
    print(f'wrote {len(names)} icons -> {os.path.normpath(OUT)}')

main()
