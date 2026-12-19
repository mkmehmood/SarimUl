#!/usr/bin/env python3
"""Regenerates shared/.../ui/components/SolarIcons.kt from the Solar Icon Set (via the @iconify-json/solar package).

Usage: npm pack @iconify-json/solar && tar xzf iconify-json-solar-*.tgz
       python3 scripts/port_solar_icons.py package/icons.json

Artwork: Solar Icon Set by 480 Design, CC BY 4.0 (https://www.figma.com/community/file/1166831539721848736).
Icons are black on a 24-unit grid and take their colour from Icon(tint = ...). `SolarIcons.Menu` is the app's signature
hamburger (three round-capped lines, large / small / medium) redrawn as outlines. Name -> icon table: solar_icon_map.py.
"""
import json, os, re, sys
import xml.etree.ElementTree as ET
sys.path.insert(0, os.path.dirname(__file__))
from solar_icon_map import SOLAR, MIRROR, STROKE_SCALE, style

SRC = sys.argv[1] if len(sys.argv) > 1 else 'package/icons.json'
OUT = os.path.join(os.path.dirname(__file__), '..', 'shared', 'src', 'commonMain', 'kotlin', 'com', 'example', 'ui', 'components', 'SolarIcons.kt')
DATA = json.load(open(SRC)); ICONS = DATA['icons']; ALIAS = DATA.get('aliases', {})
NS = '{http://www.w3.org/2000/svg}'

def body(n):
    return ICONS[n]['body'] if n in ICONS else ICONS[ALIAS[n]['parent']]['body']

def f(x): return re.sub(r'\.?0+$', '', f'{x:.4f}') if '.' in f'{x:.4f}' else f'{x:.4f}'
def ellipse(cx, cy, rx, ry):
    return f'M{f(cx-rx)} {f(cy)}A{f(rx)} {f(ry)} 0 1 0 {f(cx+rx)} {f(cy)}A{f(rx)} {f(ry)} 0 1 0 {f(cx-rx)} {f(cy)}Z'
def rrect(x, y, w, h, r):
    return (f'M{f(x+r)} {f(y)}H{f(x+w-r)}A{f(r)} {f(r)} 0 0 1 {f(x+w)} {f(y+r)}V{f(y+h-r)}A{f(r)} {f(r)} 0 0 1 {f(x+w-r)} {f(y+h)}'
            f'H{f(x+r)}A{f(r)} {f(r)} 0 0 1 {f(x)} {f(y+h-r)}V{f(y+r)}A{f(r)} {f(r)} 0 0 1 {f(x+r)} {f(y)}Z')

INHERIT = ('fill', 'stroke', 'stroke-width', 'stroke-linecap', 'stroke-linejoin', 'fill-rule', 'stroke-miterlimit')

def shapes(svg_body):
    root = ET.fromstring('<svg xmlns="http://www.w3.org/2000/svg">' + svg_body + '</svg>')
    out = []
    masks = {}
    def walk(el, inh, op):
        for ch in el:
            tag = ch.tag.replace(NS, '')
            if tag == 'mask':
                masks[ch.attrib['id']] = ' '.join(c.attrib['d'] for c in ch if c.tag.replace(NS, '') == 'path')
                continue
            st = dict(inh)
            for k in INHERIT:
                if k in ch.attrib: st[k] = ch.attrib[k]
            o = op * float(ch.attrib.get('opacity', 1))
            if tag == 'g': walk(ch, st, o); continue
            if tag == 'path': d = ch.attrib['d']
            elif tag == 'circle': d = ellipse(float(ch.attrib['cx']), float(ch.attrib['cy']), float(ch.attrib['r']), float(ch.attrib['r']))
            elif tag == 'ellipse': d = ellipse(float(ch.attrib['cx']), float(ch.attrib['cy']), float(ch.attrib['rx']), float(ch.attrib['ry']))
            elif tag == 'rect':
                a = ch.attrib; d = rrect(float(a.get('x', 0)), float(a.get('y', 0)), float(a['width']), float(a['height']), float(a.get('rx', 0)))
            else: raise SystemExit(f'unsupported element <{tag}>')
            if 'mask' in ch.attrib:  # stroke limited to its own interior == a solid shape
                mid = re.search(r'#([^)]+)', ch.attrib['mask']).group(1)
                out.append(dict(d=masks[mid], fill=True, stroke=False, w=0, cap='butt', join='miter', alpha=round(o, 3), evenodd=False))
                continue
            fill = st.get('fill', 'currentColor') != 'none'
            stroke = st.get('stroke', 'none') != 'none'
            out.append(dict(d=d, fill=fill, stroke=stroke, w=round(float(st.get('stroke-width', 1)) * STROKE_SCALE, 3), cap=st.get('stroke-linecap', 'butt'),
                            join=st.get('stroke-linejoin', 'miter'), alpha=round(o, 3), evenodd=st.get('fill-rule') == 'evenodd'))
    walk(root, {}, 1.0)
    return out

# The signature hamburger, outlined: three round-capped lines, large / small / medium (26 / 14 / 20 dp at 30dp).
def bar(x2, y): return dict(d=f'M2 {y}H{x2}', fill=False, stroke=True, w=round(2.0 * STROKE_SCALE, 3), cap='round', join='round', alpha=1.0, evenodd=False)
MENU = [bar(22.8, 6), bar(13.2, 12), bar(18, 18)]

CAP = {'butt': 'StrokeCap.Butt', 'round': 'StrokeCap.Round', 'square': 'StrokeCap.Square'}
JOIN = {'miter': 'StrokeJoin.Miter', 'round': 'StrokeJoin.Round', 'bevel': 'StrokeJoin.Bevel'}

def kotlin(name, doc, shp, mirror=False):
    lines = []
    for s in shp:
        a = [f'"{s["d"]}"']
        if not s['fill']: a.append('fill = false')
        if s['stroke']:
            a.append(f'stroke = {f(s["w"])}f')
            if s['cap'] != 'butt': a.append(f'cap = {CAP[s["cap"]]}')
            if s['join'] != 'miter': a.append(f'join = {JOIN[s["join"]]}')
        if s['alpha'] != 1.0: a.append(f'alpha = {f(s["alpha"])}f')
        if s['evenodd']: a.append('evenOdd = true')
        lines.append(f'      shape({", ".join(a)})')
    return (f'  /** {doc} */\n  val {name}: ImageVector by lazy {{\n    solarIcon("{name}"{", autoMirror = true" if mirror else ""}) {{\n'
            + '\n'.join(lines) + '\n    }\n  }\n')

items = []
for k in sorted(SOLAR):
    st = style(k); full = f'{SOLAR[k]}-{st}'
    items.append(kotlin(k, f'Material `{k}` -> Solar `{full}`.', shapes(body(full)), k in MIRROR))
items.append(kotlin('Menu', "The app's signature hamburger, outlined: three round-capped lines, large / small / medium.", MENU))
names = sorted(SOLAR) + ['Menu']
all_list = ',\n      '.join(names)

HEADER = '''package com.example.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

/*
 * GENERATED by scripts/port_solar_icons.py. Do not edit by hand: edit scripts/solar_icon_map.py and regenerate.
 *
 * Icon set: Solar Icon Set by 480 Design, licensed CC BY 4.0 (https://creativecommons.org/licenses/by/4.0/).
 * Every icon is drawn in Solar's "linear" style: pure outlines with no filled shapes. Icons are black on a 24-unit
 * grid and are coloured by Icon(tint = ...) like the Material icons they replace, so the set follows the Sarim theme
 * and dark mode.
 */

private fun solarIcon(name: String, autoMirror: Boolean = false, build: ImageVector.Builder.() -> Unit): ImageVector =
  ImageVector.Builder(
    name = "Solar.$name",
    defaultWidth = 24.dp,
    defaultHeight = 24.dp,
    viewportWidth = 24f,
    viewportHeight = 24f,
    autoMirror = autoMirror,
  ).apply(build).build()

/** One filled and/or stroked shape; [alpha] below 1 is the softer tone of a duotone icon. */
private fun ImageVector.Builder.shape(
  d: String,
  fill: Boolean = true,
  stroke: Float = 0f,
  cap: StrokeCap = StrokeCap.Butt,
  join: StrokeJoin = StrokeJoin.Miter,
  alpha: Float = 1f,
  evenOdd: Boolean = false,
) = addPath(
  pathData = PathParser().parsePathString(d).toNodes(),
  pathFillType = if (evenOdd) PathFillType.EvenOdd else PathFillType.NonZero,
  fill = if (fill) SolidColor(Color.Black) else null,
  fillAlpha = alpha,
  stroke = if (stroke > 0f) SolidColor(Color.Black) else null,
  strokeAlpha = alpha,
  strokeLineWidth = stroke,
  strokeLineCap = cap,
  strokeLineJoin = join,
)

object SolarIcons {
'''
FOOTER = f'''
  /** Every icon, for galleries and tests. */
  val all: List<ImageVector> by lazy {{
    listOf(
      {all_list},
    )
  }}
}}
'''
open(OUT, 'w', encoding='utf8').write(HEADER + '\n'.join(items) + FOOTER)
print('wrote', os.path.normpath(OUT), len(names), 'icons')

if len(sys.argv) > 2:  # redraw every icon from the parsed shapes, to compare against the original SVG
    os.makedirs(sys.argv[2], exist_ok=True)
    def svg_of(shp):
        parts = []
        for s in shp:
            at = [f'd="{s["d"]}"', 'fill="currentColor"' if s['fill'] else 'fill="none"']
            if s['stroke']: at += ['stroke="currentColor"', f'stroke-width="{s["w"]}"', f'stroke-linecap="{s["cap"]}"', f'stroke-linejoin="{s["join"]}"']
            if s['alpha'] != 1: at.append(f'opacity="{s["alpha"]}"')
            if s['evenodd']: at.append('fill-rule="evenodd"')
            parts.append('<path ' + ' '.join(at) + '/>')
        return '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24">' + ''.join(parts) + '</svg>'
    for k in SOLAR: open(f'{sys.argv[2]}/{k}.svg', 'w').write(svg_of(shapes(body(f'{SOLAR[k]}-{style(k)}'))))
    open(f'{sys.argv[2]}/Menu.svg', 'w').write(svg_of(MENU))
