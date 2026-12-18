#!/usr/bin/env node
// Builds the enchantment viewer.
//
//   node gen.js
//
// input/  (you provide)
//   enchantments.json   written by /enchantmentjson
//   effects.json        written by /enchantmentjson
//   *.jar               a Minecraft client jar (for sprite images), OR
//   textures/           the client jar's assets/minecraft/textures folder, extracted
//
// static/ (generated, safe to delete)
//   index.html, style.css, index.js, sprites/...

const fs = require('fs');
const path = require('path');
const zlib = require('zlib');

const INPUT = path.join(__dirname, 'input');
const OUT = path.join(__dirname, 'static');

// sprites the UI uses besides the ones referenced by effects.json
const UI_SPRITES = {
    pickaxe: 'items:item/diamond_pickaxe',
    sword: 'items:item/diamond_sword',
    armor: 'items:item/diamond_chestplate',
    bow: 'items:item/bow',
    chance: 'items:item/enchanted_book',
    cooldown: 'items:item/clock_00',
    threshold: 'items:item/bow_pulling_2',
};

const titleCase = (id) => id.split(/[_ ]+/).map((w) => w.charAt(0).toUpperCase() + w.slice(1)).join(' ');

function readInputJson(name) {
    const file = path.join(INPUT, name);
    if (!fs.existsSync(file)) {
        console.error(`Missing input/${name}. Run /enchantmentjson in-game first.`);
        process.exit(1);
    }
    return JSON.parse(fs.readFileSync(file, 'utf8'));
}

// --- minimal zip reader (jars are zips) -------------------------------------

function openZip(file) {
    const buf = fs.readFileSync(file);
    let eocd = buf.length - 22;
    while (eocd >= 0 && buf.readUInt32LE(eocd) !== 0x06054b50) eocd--;
    if (eocd < 0) throw new Error(`${file} is not a zip/jar`);

    const entries = new Map();
    const count = buf.readUInt16LE(eocd + 10);
    let off = buf.readUInt32LE(eocd + 16);
    for (let i = 0; i < count; i++) {
        const nameLen = buf.readUInt16LE(off + 28);
        const extraLen = buf.readUInt16LE(off + 30);
        const commentLen = buf.readUInt16LE(off + 32);
        // Windows zip tools sometimes write backslashes
        entries.set(buf.toString('utf8', off + 46, off + 46 + nameLen).replace(/\\/g, '/'), {
            method: buf.readUInt16LE(off + 10),
            size: buf.readUInt32LE(off + 20),
            local: buf.readUInt32LE(off + 42),
        });
        off += 46 + nameLen + extraLen + commentLen;
    }

    return {
        names: () => [...entries.keys()],
        read(name) {
            const e = entries.get(name);
            if (!e) return null;
            const start = e.local + 30 + buf.readUInt16LE(e.local + 26) + buf.readUInt16LE(e.local + 28);
            const data = buf.subarray(start, start + e.size);
            return e.method === 0 ? Buffer.from(data) : zlib.inflateRawSync(data);
        },
    };
}

function textureSource() {
    const dir = path.join(INPUT, 'textures');
    if (fs.existsSync(dir)) {
        return {
            name: 'input/textures/',
            read: (rel) => {
                const f = path.join(dir, rel);
                return fs.existsSync(f) ? fs.readFileSync(f) : null;
            },
            list: () => fs.readdirSync(dir, { recursive: true }).map((f) => f.replace(/\\/g, '/')),
        };
    }
    const jar = fs.readdirSync(INPUT).find((f) => f.toLowerCase().endsWith('.jar'));
    if (jar) {
        const zip = openZip(path.join(INPUT, jar));
        const prefix = 'assets/minecraft/textures/';
        const textures = zip.names().filter((n) => n.startsWith(prefix) && n.endsWith('.png')).map((n) => n.slice(prefix.length));
        return { name: `input/${jar}`, read: (rel) => zip.read(prefix + rel), list: () => textures };
    }
    return null;
}

// Where a sprite's texture may live inside assets/minecraft/textures/, most likely first.
// "gui:hud/heart/full"   -> gui/sprites/hud/heart/full.png
// "gui:mob_effect/speed" -> mob_effect/speed.png (mob effects have their own folder)
// "items:item/elytra"    -> item/elytra.png
function spriteTexturePaths(sprite) {
    const i = sprite.lastIndexOf(':');
    const atlas = i < 0 ? 'blocks' : sprite.slice(0, i).replace(/^minecraft:/, '');
    const p = i < 0 ? sprite : sprite.slice(i + 1);
    const paths = [];
    if (atlas === 'gui') paths.push(`gui/sprites/${p}.png`);
    if (atlas === 'particles') paths.push(`particle/${p}.png`);
    paths.push(`${p}.png`, `gui/sprites/${p}.png`, `gui/${p}.png`);
    return [...new Set(paths)];
}

// first candidate path that exists; failing that, any texture with the same "folder/name.png" ending
function findTexture(source, sprite) {
    for (const rel of spriteTexturePaths(sprite)) {
        const data = source.read(rel);
        if (data) return { rel, data };
    }
    const tail = '/' + sprite.slice(sprite.lastIndexOf(':') + 1) + '.png';
    const rel = source.list().find((f) => ('/' + f).endsWith(tail));
    return rel ? { rel, data: source.read(rel) } : null;
}

// --- build -------------------------------------------------------------------

function build() {
    const enchantments = readInputJson('enchantments.json');
    const effects = readInputJson('effects.json');

    // tokens like {slow_falling} that effects.sk doesn't define: assume a vanilla effect icon
    for (const e of enchantments) {
        for (const l of [...e.levels, e.ascended].filter(Boolean)) {
            for (const [, name] of l.description.matchAll(/\{([a-z0-9_]+)(?::\d+)?\}/g)) {
                if (!effects[name]) {
                    effects[name] = { type: 'effect', name: titleCase(name), sprites: [`gui:mob_effect/${name}`] };
                    console.warn(`note: {${name}} isn't in effects.json, assuming gui:mob_effect/${name}`);
                }
            }
        }
    }

    fs.rmSync(OUT, { recursive: true, force: true });
    fs.mkdirSync(OUT, { recursive: true });

    // sprites
    const wanted = new Set([...Object.values(effects).flatMap((e) => e.sprites), ...Object.values(UI_SPRITES)]);
    const sprites = {};
    const source = textureSource();
    if (!source) {
        console.warn('No textures: put a Minecraft client jar (or its assets/minecraft/textures folder as input/textures) in input/. Icons will show as text.');
    } else {
        const missing = [];
        for (const sprite of wanted) {
            const found = findTexture(source, sprite);
            if (!found) {
                missing.push(sprite);
                continue;
            }
            const { rel, data } = found;
            const dest = path.join(OUT, 'sprites', rel);
            fs.mkdirSync(path.dirname(dest), { recursive: true });
            fs.writeFileSync(dest, data);
            sprites[sprite] = `sprites/${rel}`;
        }
        console.log(`Sprites: ${Object.keys(sprites).length} copied from ${source.name}`);
        if (missing.length) console.warn(`Sprites not found (shown as text): ${missing.join(', ')}`);
    }

    const data = {
        enchantments: [...enchantments].sort((a, b) => a.enchantment.localeCompare(b.enchantment)),
        effects,
        sprites,
        ui: UI_SPRITES,
        generated: new Date().toISOString(),
    };

    fs.writeFileSync(path.join(OUT, 'index.html'), HTML);
    fs.writeFileSync(path.join(OUT, 'style.css'), CSS);
    fs.writeFileSync(path.join(OUT, 'index.js'), `(${app.toString()})(${JSON.stringify(data)});\n`);

    console.log(`Built static/ with ${enchantments.length} enchantments, ${Object.keys(effects).length} effects/icons.`);
}

// --- page --------------------------------------------------------------------

const HTML = `<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Enchantments</title>
<link rel="stylesheet" href="style.css">
</head>
<body>
<header class="top">
  <div class="top-inner">
    <h1>Enchantments</h1>
    <div class="controls">
      <input id="search" type="search" placeholder="Search name or effect…" autocomplete="off">
      <nav id="types" aria-label="Item type"></nav>
      <fieldset id="rarities" class="rarities" aria-label="Rarity">
        <label class="toggle common"><input type="checkbox" value="common" checked> Common</label>
        <label class="toggle legendary"><input type="checkbox" value="legendary" checked> Legendary</label>
        <label class="toggle ultimate"><input type="checkbox" value="ultimate" checked> Ultimate</label>
      </fieldset>
      <label class="sort">Sort
        <select id="sort">
          <option value="name-asc">Name (A–Z)</option>
          <option value="name-desc">Name (Z–A)</option>
          <option value="cost-asc">Total cost (low → high)</option>
          <option value="cost-desc">Total cost (high → low)</option>
          <option value="rarity-asc">Rarity (common first)</option>
          <option value="rarity-desc">Rarity (rarest first)</option>
          <option value="type">Item type</option>
          <option value="cooldown-asc">Cooldown (shortest first)</option>
          <option value="chance-desc">Chance (highest first)</option>
          <option value="maxlevel-desc">Max level (highest first)</option>
        </select>
      </label>
    </div>
  </div>
</header>
<main id="grid"></main>
<p id="empty" hidden>No enchantments match.</p>
<footer id="foot"></footer>
<script src="index.js"></script>
</body>
</html>
`;

const CSS = `:root {
  --bg: #121418;
  --panel: #1b1e24;
  --panel-2: #22262e;
  --border: #2d323c;
  --text: #e7e9ec;
  --muted: #959cab;
  --accent: #7cc4ff;
  --gold: #ffd54f;
  --rainbow: linear-gradient(90deg, #ff5f6d, #ffc371, #f9f871, #6ee7b7, #60a5fa, #a78bfa, #f472b6, #ff5f6d);
  --pickaxe: #6fd3c1;
  --sword: #7cc4ff;
  --armor: #b9c2cf;
  --bow: #f0a868;
  --radius: 10px;
}
* { box-sizing: border-box; }
html { color-scheme: dark; }
body {
  margin: 0;
  background: var(--bg);
  color: var(--text);
  font: 15px/1.5 system-ui, -apple-system, "Segoe UI", Roboto, sans-serif;
}
button, input { font: inherit; color: inherit; }

.top {
  position: sticky; top: 0; z-index: 10;
  background: rgba(18, 20, 24, .92);
  backdrop-filter: blur(8px);
  border-bottom: 1px solid var(--border);
}
.top-inner {
  max-width: 1280px; margin: 0 auto; padding: 14px 20px;
  display: flex; flex-wrap: wrap; align-items: center; gap: 12px 24px;
}
h1 { margin: 0; font-size: 20px; font-weight: 650; letter-spacing: .2px; }
.controls { display: flex; flex-wrap: wrap; align-items: center; gap: 10px 14px; flex: 1; }
#search {
  flex: 1 1 220px; max-width: 340px;
  padding: 8px 12px; border-radius: 8px;
  background: var(--panel); border: 1px solid var(--border);
  outline: none;
}
#search:focus { border-color: var(--accent); }
#types { display: flex; gap: 4px; flex-wrap: wrap; }
.chip {
  display: inline-flex; align-items: center; gap: 6px;
  padding: 6px 12px; border-radius: 999px;
  background: var(--panel); border: 1px solid var(--border);
  cursor: pointer; white-space: nowrap;
}
.chip:hover { border-color: #3d4452; }
.chip.on { background: var(--panel-2); border-color: var(--accent); }
.chip .count { color: var(--muted); font-size: 12px; font-variant-numeric: tabular-nums; }
.sort { display: inline-flex; align-items: center; gap: 8px; color: var(--muted); margin-left: auto; }
#sort {
  padding: 6px 10px; border-radius: 8px; cursor: pointer;
  background: var(--panel); border: 1px solid var(--border); color: var(--text);
}
#sort:focus { outline: none; border-color: var(--accent); }
.toggle { display: inline-flex; align-items: center; gap: 6px; color: var(--muted); cursor: pointer; user-select: none; }
.toggle input { accent-color: #a78bfa; }
.rarities { display: inline-flex; gap: 12px; border: 0; margin: 0; padding: 0; }
.toggle.legendary input { accent-color: var(--gold); }
.toggle.ultimate input { accent-color: #ff3b3b; }
.toggle.legendary { color: var(--gold); }
.toggle.ultimate { color: #ff8a80; }

#grid {
  max-width: 1280px; margin: 0 auto; padding: 20px;
  display: grid; gap: 14px;
  grid-template-columns: repeat(auto-fill, minmax(340px, 1fr));
  /* every row as tall as the tallest card, so all cards match */
  grid-auto-rows: 1fr;
}
#empty { text-align: center; color: var(--muted); }
#foot { text-align: center; color: var(--muted); font-size: 12px; padding: 8px 20px 28px; }

.card {
  background: var(--panel);
  border: 1px solid var(--border);
  border-top: 3px solid var(--type-color, var(--border));
  border-radius: var(--radius);
  padding: 14px 16px 16px;
  display: flex; flex-direction: column; gap: 12px;
}
.card.pickaxe { --type-color: var(--pickaxe); }
.card.sword { --type-color: var(--sword); }
.card.armor { --type-color: var(--armor); }
.card.bow { --type-color: var(--bow); }

/* legendaries: their own color on the top bar, title and badge */
.card { position: relative; overflow: hidden; }
.card.legendary { --type-color: var(--ench, var(--gold)); box-shadow: 0 10px 28px -16px var(--ench, var(--gold)); }
.card.legendary h2 { color: var(--ench, var(--gold)); }

/* ultimates (one of each on the server): animated frame in their color and gold, glow, wielder */
.card.ultimate {
  --type-color: var(--ench, #ff3b3b);
  --frame: linear-gradient(90deg, var(--ench, #ff3b3b), var(--gold), var(--ench, #ff3b3b), var(--gold), var(--ench, #ff3b3b));
  border: 0; padding: 17px; /* the frame (::after) replaces the border */
  background:
    radial-gradient(90% 55% at 0% 0%, color-mix(in srgb, var(--ench, #ff3b3b) 16%, transparent), transparent 60%),
    radial-gradient(90% 55% at 100% 100%, rgba(255, 213, 79, .10), transparent 60%),
    var(--panel);
  box-shadow: 0 10px 34px -12px var(--ench, #ff3b3b), 0 0 0 1px rgba(255, 213, 79, .06);
  transition: box-shadow .2s, transform .2s;
}
.card.ultimate:hover { box-shadow: 0 14px 44px -10px var(--ench, #ff3b3b); transform: translateY(-2px); }
/* thick bar on top */
.card.ultimate::before {
  content: ""; position: absolute; top: 0; left: 0; right: 0; height: 3px;
  background: var(--frame); background-size: 200% 100%;
  animation: rainbow 4s linear infinite;
}
/* 1px frame all the way round */
.card.ultimate::after {
  content: ""; position: absolute; inset: 0; border-radius: inherit; padding: 1px;
  background: var(--frame); background-size: 200% 100%;
  animation: rainbow 4s linear infinite;
  -webkit-mask: linear-gradient(#000 0 0) content-box, linear-gradient(#000 0 0);
  -webkit-mask-composite: xor; mask-composite: exclude;
  pointer-events: none;
}
.card.ultimate h2 {
  background: var(--frame); background-size: 200% 100%;
  -webkit-background-clip: text; background-clip: text; color: transparent;
  animation: rainbow 6s linear infinite;
}
.wielder {
  display: flex; align-items: center; gap: 8px; font-size: 13px;
  padding: 6px 10px; border-radius: 8px; background: var(--panel-2);
}
.wielder .label { color: var(--muted); }
.wielder b { color: var(--text); }
.wielder.free b { color: #6ee7b7; }
.wielder .rule { margin-left: auto; color: var(--muted); font-size: 12px; }
@keyframes rainbow { from { background-position: 200% 0; } to { background-position: 0 0; } }
@media (prefers-reduced-motion: reduce) {
  .card.ultimate::before, .card.ultimate::after, .card.ultimate h2, .badge.ult, .lvl.asc, .ascended .desc .num, .ascended .desc sup { animation: none; }
  .card.ultimate:hover { transform: none; }
}

.card-head { display: flex; align-items: center; justify-content: space-between; gap: 10px; }
.card h2 { margin: 0; font-size: 17px; font-weight: 650; }
.badges { display: flex; gap: 6px; flex-shrink: 0; }
.badge {
  display: inline-flex; align-items: center; gap: 5px;
  font-size: 12px; padding: 2px 8px; border-radius: 999px;
  background: var(--panel-2); color: var(--type-color, var(--muted));
}
.badge.leg { color: #1a1424; font-weight: 700; background: var(--ench, var(--gold)); }
.badge.ult {
  color: #1a1424; font-weight: 700;
  background: var(--frame); background-size: 200% 100%;
  animation: rainbow 4s linear infinite;
  box-shadow: 0 0 12px -3px var(--ench, #ff3b3b);
}

.levels { display: flex; gap: 4px; }
/* every level shares one row, so 10+ levels shrink instead of wrapping */
.lvl {
  flex: 1 1 0; min-width: 0; max-width: 44px; padding: 3px 0; border-radius: 6px;
  white-space: nowrap; overflow: hidden;
  background: var(--panel-2); border: 1px solid var(--border);
  cursor: pointer; font-size: 13px; font-variant-numeric: tabular-nums;
}
.lvl:hover { border-color: #3d4452; }
.lvl.on { border-color: var(--type-color, var(--accent)); background: #2a303a; }
/* ascended level button: rainbow text, rainbow fill when selected */
.lvl.asc { margin-left: 6px; border-style: dashed; font-weight: 650; }
.lvl.asc, .ascended .desc .num, .ascended .desc sup {
  background-image: var(--rainbow); background-size: 200% 100%;
  -webkit-background-clip: text; background-clip: text; color: transparent;
  animation: rainbow 6s linear infinite;
}
.lvl.asc.on {
  -webkit-background-clip: border-box; background-clip: border-box;
  color: #1a1424; border: 1px solid transparent;
  box-shadow: 0 0 12px -3px rgba(167, 139, 250, .8);
}

/* description takes the spare height so stats + cost sit at the bottom of every card */
.desc { margin: 0; flex: 1; }
.desc .num { color: #fff; font-weight: 550; }

.stats { display: flex; flex-wrap: wrap; gap: 6px; margin: 0; }
.stat {
  display: inline-flex; align-items: center; gap: 6px;
  padding: 4px 10px; border-radius: 8px;
  background: var(--panel-2); font-size: 13px;
}
.stat .label { color: var(--muted); }
.stat b { font-weight: 600; font-variant-numeric: tabular-nums; }

.cost {
  display: flex; flex-wrap: wrap; justify-content: space-between; gap: 4px 12px;
  padding-top: 10px; border-top: 1px solid var(--border);
  font-size: 13px; font-variant-numeric: tabular-nums;
}
.cost .muted, .muted { color: var(--muted); }
.cost.asc-note { color: #c4b5fd; font-weight: 600; }

.sprite {
  display: inline-block; width: 1.2em; height: 1.2em;
  background-size: 100% auto; background-repeat: no-repeat; background-position: top center;
  image-rendering: pixelated; vertical-align: -.25em;
}
.token { white-space: nowrap; }
.token sup { font-size: .7em; margin-left: 1px; color: var(--text); }
.sprite-text {
  display: inline-block; padding: 0 5px; border-radius: 4px;
  background: var(--panel-2); font-size: .85em; color: var(--accent);
}
`;

// runs in the browser; gen.js inlines it into index.js with the data
function app(DATA) {
    const TYPES = [['all', 'All'], ['pickaxe', 'Pickaxe'], ['sword', 'Sword'], ['armor', 'Armor'], ['bow', 'Bow']];
    const store = {
        get: (k) => { try { return localStorage.getItem(k); } catch { return null; } },
        set: (k, v) => { try { localStorage.setItem(k, v); } catch {} },
    };
    const state = {
        type: 'all', query: '', rarities: new Set(['common', 'legendary', 'ultimate']), level: {}, sort: store.get('sort') || 'name-asc',
    };
    // older exports only had "ultimate": true (what legendary used to be called)
    const rarityOf = (e) => e.rarity || (e.ultimate ? 'legendary' : 'common');
    const RARITY_RANK = { common: 0, legendary: 1, ultimate: 2 };
    const rank = (e) => RARITY_RANK[rarityOf(e)];

    // --- sorting ---
    const TYPE_ORDER = ['pickaxe', 'sword', 'armor', 'bow'];
    const maxEntry = (e) => e.levels.find((l) => l.level === e['max level']) || e.levels[0];
    const totalCost = (e) =>
        e.levels.filter((l) => l.level <= e['max level']).reduce((a, l) => a + (l['money cost'] || 0) + (l['dust cost'] || 0) / 1e6, 0);
    const byName = (a, b) => a.enchantment.localeCompare(b.enchantment);
    // missing values (no cooldown / no chance) always sort last
    const byOptional = (get, dir) => (a, b) => {
        const x = get(a), y = get(b);
        if (x == null && y == null) return 0;
        if (x == null) return 1;
        if (y == null) return -1;
        return (x - y) * dir;
    };
    const SORTS = {
        'name-asc': byName,
        'name-desc': (a, b) => -byName(a, b),
        'cost-asc': (a, b) => totalCost(a) - totalCost(b),
        'cost-desc': (a, b) => totalCost(b) - totalCost(a),
        'rarity-asc': (a, b) => rank(a) - rank(b) || totalCost(a) - totalCost(b),
        'rarity-desc': (a, b) => rank(b) - rank(a) || totalCost(b) - totalCost(a),
        type: (a, b) => TYPE_ORDER.indexOf(a.type) - TYPE_ORDER.indexOf(b.type) || rank(b) - rank(a),
        'cooldown-asc': byOptional((e) => maxEntry(e).cooldown, 1),
        'chance-desc': byOptional((e) => maxEntry(e).chance, -1),
        'maxlevel-desc': (a, b) => b['max level'] - a['max level'],
    };
    const sorted = (list) => [...list].sort((a, b) => (SORTS[state.sort] || byName)(a, b) || byName(a, b));
    const byId = new Map(DATA.enchantments.map((e) => [e.enchantment, e]));

    const $ = (s) => document.querySelector(s);
    const esc = (s) => String(s).replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[c]);
    const titleCase = (id) => id.split(/[_ ]+/).map((w) => w.charAt(0).toUpperCase() + w.slice(1)).join(' ');
    const roman = (n) => {
        const map = [[10, 'X'], [9, 'IX'], [5, 'V'], [4, 'IV'], [1, 'I']];
        let out = '';
        for (const [v, r] of map) while (n >= v) { out += r; n -= v; }
        return out;
    };

    const pct = (v) => {
        const p = Math.min(v, 1) * 100;
        return `${p >= 1 ? +p.toFixed(2) : +p.toPrecision(3)}%`;
    };
    const secs = (s) => {
        if (s < 60) return `${+s.toFixed(2)}s`;
        const m = Math.floor(s / 60);
        const r = +(s - m * 60).toFixed(2);
        return r ? `${m}m ${r}s` : `${m}m`;
    };
    const money = (n) => {
        if (n >= 1e6) return `$${+(n / 1e6).toFixed(2)}M`;
        if (n >= 1e3) return `$${+(n / 1e3).toFixed(1)}k`;
        return `$${n}`;
    };

    function sprites(list, fallback) {
        const imgs = (list || [])
            .filter((s) => DATA.sprites[s])
            .map((s) => `<span class="sprite" style="background-image:url('${DATA.sprites[s]}')"></span>`);
        return imgs.length ? imgs.join('') : `<span class="sprite-text">${esc(fallback)}</span>`;
    }
    const ui = (key, fallback) => (DATA.sprites[DATA.ui[key]] ? sprites([DATA.ui[key]], fallback) : '');

    function token(name, amp) {
        const e = DATA.effects[name];
        const label = e ? e.name : titleCase(name);
        const full = amp ? `${label} ${roman(+amp)}` : label;
        return `<span class="token" title="${esc(full)}">${sprites(e && e.sprites, label)}${amp ? `<sup>${amp}</sup>` : ''}</span>`;
    }

    const describe = (text) =>
        esc(text)
            .replace(/\{([a-z0-9_]+)(?::(\d+))?\}/g, (_, name, amp) => token(name, amp))
            .replace(/(^|[\s(\-$])(\d+(?:\.\d+)?(?:%|m|s|x|k|M)?)(?=[\s,.)/<]|$)/gm, '$1<span class="num">$2</span>')
            // ultimates can have more than one line
            .replace(/\n/g, '<br>');

    const dust = (n) => `${DATA.effects.dust ? sprites(DATA.effects.dust.sprites, 'dust') : 'dust '}${n.toLocaleString()}`;

    const levelOf = (e) => state.level[e.enchantment] ?? e['max level'];

    function card(e) {
        const lvl = levelOf(e);
        const isAscended = lvl === 'ascended' && !!e.ascended;
        const entry = isAscended ? e.ascended : e.levels.find((l) => l.level === lvl) || e.levels[0];

        const buttons =
            e.levels
                .map((l) => `<button class="lvl${l.level === lvl ? ' on' : ''}" data-level="${l.level}" title="Level ${l.level}">${roman(l.level)}</button>`)
                .join('') +
            (e.ascended
                ? `<button class="lvl asc${isAscended ? ' on' : ''}" data-level="ascended" title="Ascended (not purchasable)">✦</button>`
                : '');

        const stats = [];
        if (entry.chance != null) stats.push(['chance', 'Chance', pct(entry.chance)]);
        if (entry.cooldown != null) stats.push(['cooldown', 'Cooldown', secs(entry.cooldown)]);
        if (entry.threshold != null) stats.push(['threshold', 'Min. draw', pct(entry.threshold)]);

        let cost;
        if (isAscended) {
            cost = `<div class="cost asc-note">✦ Ascended: can't be bought</div>`;
        } else if (lvl > 1) {
            const total = e.levels
                .filter((l) => l.level > 1 && l.level <= lvl)
                .reduce((a, l) => ({ m: a.m + (l['money cost'] || 0), d: a.d + (l['dust cost'] || 0) }), { m: 0, d: 0 });
            cost = `<div class="cost">
                <span>Upgrade: ${money(entry['money cost'] || 0)} · ${dust(entry['dust cost'] || 0)}</span>
                <span class="muted">Total from I: ${money(total.m)} · ${dust(total.d)}</span>
            </div>`;
        } else {
            cost = `<div class="cost muted">Base level</div>`;
        }

        const rarity = rarityOf(e);
        const color = /^#[0-9a-f]{6}$/i.test(e.color || '') ? ` style="--ench:${e.color}"` : '';
        const badge = { legendary: '<span class="badge leg">Legendary</span>', ultimate: '<span class="badge ult">✦ Ultimate</span>' }[rarity] || '';
        const wielder = rarity !== 'ultimate' ? ''
            : e.wielder
                ? `<div class="wielder"><span class="label">Wielder</span><b>${esc(e.wielder)}</b><span class="rule">1 of 1</span></div>`
                : `<div class="wielder free"><span class="label">Wielder</span><b>Unclaimed: still in the pool</b><span class="rule">1 of 1</span></div>`;

        return `<article class="card ${e.type} ${rarity}${isAscended ? ' ascended' : ''}" data-id="${esc(e.enchantment)}"${color}>
            <div class="card-head">
                <h2>${esc(titleCase(e.enchantment))}</h2>
                <div class="badges">
                    ${badge}
                    <span class="badge">${ui(e.type, '')}${esc(titleCase(e.type))}</span>
                </div>
            </div>
            ${wielder}
            <div class="levels">${buttons}</div>
            <p class="desc">${describe(entry.description)}</p>
            ${stats.length ? `<div class="stats">${stats.map(([k, label, v]) => `<span class="stat">${ui(k, '')}<span class="label">${label}</span><b>${v}</b></span>`).join('')}</div>` : ''}
            ${cost}
        </article>`;
    }

    const searchText = (e) => (titleCase(e.enchantment) + ' ' + [...e.levels, e.ascended].filter(Boolean).map((l) => l.description).join(' ')).toLowerCase().replace(/_/g, ' ');
    const matches = (e, ignoreType) =>
        (ignoreType || state.type === 'all' || e.type === state.type) &&
        state.rarities.has(rarityOf(e)) &&
        (!state.query || searchText(e).includes(state.query));

    function render() {
        $('#types').innerHTML = TYPES.map(([key, label]) => {
            const n = DATA.enchantments.filter((e) => (key === 'all' || e.type === key) && matches(e, true)).length;
            return `<button class="chip${state.type === key ? ' on' : ''}" data-type="${key}">${key !== 'all' ? ui(key, '') : ''}${label}<span class="count">${n}</span></button>`;
        }).join('');

        const list = sorted(DATA.enchantments.filter((e) => matches(e)));
        $('#grid').innerHTML = list.map(card).join('');
        $('#empty').hidden = list.length > 0;
    }

    $('#search').addEventListener('input', (ev) => {
        state.query = ev.target.value.trim().toLowerCase();
        render();
    });
    $('#rarities').addEventListener('change', (ev) => {
        if (ev.target.checked) state.rarities.add(ev.target.value);
        else state.rarities.delete(ev.target.value);
        render();
    });
    $('#sort').value = SORTS[state.sort] ? state.sort : 'name-asc';
    $('#sort').addEventListener('change', (ev) => {
        state.sort = ev.target.value;
        store.set('sort', state.sort);
        render();
    });
    $('#types').addEventListener('click', (ev) => {
        const b = ev.target.closest('[data-type]');
        if (!b) return;
        state.type = b.dataset.type;
        render();
    });
    $('#grid').addEventListener('click', (ev) => {
        const b = ev.target.closest('.lvl');
        if (!b) return;
        const el = b.closest('.card');
        const e = byId.get(el.dataset.id);
        state.level[e.enchantment] = b.dataset.level === 'ascended' ? 'ascended' : +b.dataset.level;
        el.outerHTML = card(e);
    });

    $('#foot').textContent = `${DATA.enchantments.length} enchantments · generated ${new Date(DATA.generated).toLocaleString()}`;
    render();
}

build();
