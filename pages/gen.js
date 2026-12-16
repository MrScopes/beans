#!/usr/bin/env node
// Builds the enchantment viewer.
//
//   node gen.js
//
// input/  (you provide)
//   enchantments.json   written by /enchantmentjson
//   effects.json        written by /enchantmentjson
//   metrics.json        written by /enchantmentjson or /metrics export (optional: no Metrics view without it)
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
    heart: 'gui:hud/heart/full',
};

const titleCase = (id) => id.split(/[_ ]+/).map((w) => w.charAt(0).toUpperCase() + w.slice(1)).join(' ');

function readInputJson(name, optional = false) {
    const file = path.join(INPUT, name);
    if (!fs.existsSync(file)) {
        if (optional) return null;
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
    const metrics = readInputJson('metrics.json', true);
    if (!metrics) console.warn('No input/metrics.json: building without the Metrics view. Run /metrics export in-game.');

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
        metrics,
        generated: new Date().toISOString(),
    };

    fs.writeFileSync(path.join(OUT, 'index.html'), HTML);
    fs.writeFileSync(path.join(OUT, 'style.css'), CSS);
    fs.writeFileSync(path.join(OUT, 'index.js'), `(${app.toString()})(${JSON.stringify(data)});\n`);

    console.log(`Built static/ with ${enchantments.length} enchantments, ${Object.keys(effects).length} effects/icons${metrics ? `, metrics for ${Object.keys(metrics.causes || {}).length} causes` : ''}.`);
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
    <nav id="views" aria-label="View">
      <button class="chip on" data-view="cards">Enchantments</button>
      <button class="chip" data-view="metrics">Metrics</button>
    </nav>
    <div class="controls">
      <input id="search" type="search" placeholder="Search name or effect…" autocomplete="off">
      <nav id="types" aria-label="Item type"></nav>
      <label class="toggle"><input type="checkbox" id="ultimate"> Ultimates only</label>
      <label class="sort" data-for="cards">Sort
        <select id="sort">
          <option value="name-asc">Name (A–Z)</option>
          <option value="name-desc">Name (Z–A)</option>
          <option value="cost-asc">Total cost (low → high)</option>
          <option value="cost-desc">Total cost (high → low)</option>
          <option value="rarity-asc">Rarity (common first)</option>
          <option value="rarity-desc">Rarity (ultimates first)</option>
          <option value="type">Item type</option>
          <option value="cooldown-asc">Cooldown (shortest first)</option>
          <option value="chance-desc">Chance (highest first)</option>
          <option value="maxlevel-desc">Max level (highest first)</option>
        </select>
      </label>
      <span class="mctl" data-for="metrics" hidden>
        <label class="sort" title="Each enchant starts a new version when its balance values change, or with /metrics mark">Period
          <select id="period">
            <option value="current">Current balance</option>
            <option value="previous">Before last change</option>
            <option value="compare">Before vs after</option>
            <option value="all">All time</option>
          </select>
        </label>
        <label class="sort">Per
          <select id="per">
            <option value="10">10</option>
            <option value="100" selected>100</option>
            <option value="1000">1000</option>
          </select>
        </label>
        <label class="sort">Sort
          <select id="msort">
            <option value="grade">Grade</option>
            <option value="value">Value per use</option>
            <option value="uses">Most data</option>
            <option value="name">Name</option>
          </select>
        </label>
      </span>
    </div>
  </div>
</header>
<main id="grid"></main>
<section id="metrics" hidden></section>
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
  --ultimate: #f2c14e;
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

/* ultimates: animated rainbow frame, glow, title and badge */
.card { position: relative; overflow: hidden; }
.card.ultimate {
  --type-color: #c4b5fd;
  border: 0; padding: 17px; /* the rainbow frame (::after) replaces the border */
  background:
    radial-gradient(90% 55% at 0% 0%, rgba(255, 95, 109, .10), transparent 60%),
    radial-gradient(90% 55% at 100% 100%, rgba(96, 165, 250, .10), transparent 60%),
    var(--panel);
  box-shadow:
    -8px 0 28px -14px rgba(255, 95, 109, .55),
    8px 0 28px -14px rgba(96, 165, 250, .55),
    0 10px 30px -12px rgba(167, 139, 250, .55);
  transition: box-shadow .2s, transform .2s;
}
.card.ultimate:hover {
  box-shadow:
    -10px 0 36px -12px rgba(255, 95, 109, .75),
    10px 0 36px -12px rgba(96, 165, 250, .75),
    0 14px 40px -10px rgba(167, 139, 250, .75);
  transform: translateY(-2px);
}
/* thick bar on top */
.card.ultimate::before {
  content: ""; position: absolute; top: 0; left: 0; right: 0; height: 3px;
  background: var(--rainbow); background-size: 200% 100%;
  animation: rainbow 4s linear infinite;
}
/* 1px rainbow border all the way round */
.card.ultimate::after {
  content: ""; position: absolute; inset: 0; border-radius: inherit; padding: 1px;
  background: var(--rainbow); background-size: 200% 100%;
  animation: rainbow 4s linear infinite;
  -webkit-mask: linear-gradient(#000 0 0) content-box, linear-gradient(#000 0 0);
  -webkit-mask-composite: xor; mask-composite: exclude;
  pointer-events: none;
}
.card.ultimate h2 {
  background: var(--rainbow); background-size: 200% 100%;
  -webkit-background-clip: text; background-clip: text; color: transparent;
  animation: rainbow 6s linear infinite;
}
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
.badge.ult {
  color: #1a1424; font-weight: 700;
  background: var(--rainbow); background-size: 200% 100%;
  animation: rainbow 4s linear infinite;
  box-shadow: 0 0 12px -3px rgba(167, 139, 250, .8);
}

.levels { display: flex; flex-wrap: wrap; gap: 4px; }
.lvl {
  min-width: 36px; padding: 3px 8px; border-radius: 6px;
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

/* --- view switch + metrics --- */
#views { display: flex; gap: 4px; }
.mctl { display: inline-flex; flex-wrap: wrap; gap: 10px 14px; margin-left: auto; }
.mctl .sort { margin-left: 0; }
.mctl select { padding: 6px 10px; border-radius: 8px; cursor: pointer; background: var(--panel); border: 1px solid var(--border); color: var(--text); }
#metrics { max-width: 1280px; margin: 0 auto; padding: 20px; display: flex; flex-direction: column; gap: 18px; }
.tiles { display: grid; gap: 10px; grid-template-columns: repeat(auto-fill, minmax(170px, 1fr)); }
.tile { background: var(--panel); border: 1px solid var(--border); border-radius: var(--radius); padding: 12px 14px; }
.tile .label { color: var(--muted); font-size: 12px; }
.tile .big { font-size: 22px; font-weight: 650; font-variant-numeric: tabular-nums; }
.tile .sub { color: var(--muted); font-size: 12px; }
.mhead { display: flex; flex-wrap: wrap; align-items: baseline; justify-content: space-between; gap: 6px 16px; }
.mhead h2 { margin: 0; font-size: 16px; }
.note { color: var(--muted); font-size: 13px; margin: 0; }
.mtable { width: 100%; border-collapse: collapse; font-size: 13px; font-variant-numeric: tabular-nums; }
.mtable th { text-align: left; color: var(--muted); font-weight: 500; padding: 6px 8px; border-bottom: 1px solid var(--border); white-space: nowrap; }
.mtable td { padding: 7px 8px; border-bottom: 1px solid var(--border); vertical-align: middle; }
.mtable td.num, .mtable th.num { text-align: right; }
.mtable tr.row { cursor: pointer; }
.mtable tr.row:hover td { background: var(--panel); }
.mtable tr.open td { background: var(--panel); }
.mtable .name { display: inline-flex; align-items: center; gap: 6px; font-weight: 600; }
.mtable .ultmark { color: var(--ultimate); font-size: 11px; }
.detail td { background: #171a1f; padding: 12px 14px 16px; }
.detail h3 { margin: 4px 0 8px; font-size: 13px; color: var(--muted); font-weight: 600; text-transform: uppercase; letter-spacing: .4px; }
.detail .mtable { margin-bottom: 12px; }
.versions { list-style: none; margin: 0; padding: 0; display: flex; flex-direction: column; gap: 6px; }
.versions li { background: var(--panel); border-radius: 8px; padding: 8px 10px; }
.versions .diff { color: var(--muted); font-size: 12px; margin-top: 2px; }
.versions .diff b { color: var(--text); font-weight: 550; }
.delta.up { color: #6ee7b7; }
.delta.down { color: #ff8a8a; }
.grade {
  display: inline-flex; align-items: center; justify-content: center;
  min-width: 26px; height: 22px; padding: 0 6px; border-radius: 6px;
  font-weight: 750; font-size: 13px; color: #121418; background: #59606e;
}
.grade.S { background: #c4b5fd; } .grade.A { background: #6ee7b7; } .grade.B { background: #7cc4ff; }
.grade.C { background: #f2c14e; } .grade.D { background: #f0a868; } .grade.F { background: #ff8a8a; }
.grade.none { background: var(--panel-2); color: var(--muted); }
.card .grade { height: 20px; font-size: 12px; }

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
        type: 'all', query: '', ultimate: false, level: {}, sort: store.get('sort') || 'name-asc',
        view: location.hash === '#metrics' ? 'metrics' : 'cards',
        period: store.get('period') || 'current', per: store.get('per') || '100', msort: store.get('msort') || 'grade',
        open: new Set(),
    };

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
        'rarity-asc': (a, b) => !!a.ultimate - !!b.ultimate || totalCost(a) - totalCost(b),
        'rarity-desc': (a, b) => !!b.ultimate - !!a.ultimate || totalCost(b) - totalCost(a),
        type: (a, b) => TYPE_ORDER.indexOf(a.type) - TYPE_ORDER.indexOf(b.type) || !!b.ultimate - !!a.ultimate,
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
            .replace(/(^|[\s(\-$])(\d+(?:\.\d+)?(?:%|m|s|x|k|M)?)(?=[\s,.)/<]|$)/g, '$1<span class="num">$2</span>');

    const dust = (n) => `${DATA.effects.dust ? sprites(DATA.effects.dust.sprites, 'dust') : 'dust '}${n.toLocaleString()}`;

    const levelOf = (e) => state.level[e.enchantment] ?? e['max level'];

    // --- metrics (input/metrics.json) ---------------------------------------
    // causes: an enchant id, or a baseline ("mining", "melee", "bow"). each has versions: a new one
    // starts when its balance values change, so a period picks which versions are pooled
    const MET = DATA.metrics && DATA.metrics.causes ? DATA.metrics : null;
    // a level needs this much data before it's graded
    const MIN_USES = { pickaxe: 2000, sword: 150, bow: 150, armor: 150 };
    const UNIT = { pickaxe: 'blocks mined', sword: 'hits', bow: 'arrow hits', armor: 'hits taken' };
    const BASE = { pickaxe: 'mining', sword: 'melee', bow: 'bow' };
    const ASCENDED = 100;

    const versionsOf = (id) => (MET && MET.causes[id] ? MET.causes[id].versions : []);
    function periodVersions(id, period) {
        const vs = versionsOf(id);
        if (!vs.length) return [];
        if (period === 'all') return vs;
        if (period === 'previous') return vs.length > 1 ? [vs[vs.length - 2]] : [];
        return [vs[vs.length - 1]];
    }
    const addStats = (into, from) => {
        for (const [k, v] of Object.entries(from || {})) into[k] = (into[k] || 0) + (+v || 0);
        return into;
    };
    function pooled(id, period) {
        const versions = periodVersions(id, period);
        const levels = {};
        const total = {};
        let players = 0;
        for (const v of versions) {
            for (const [l, st] of Object.entries(v.levels || {})) {
                addStats((levels[l] ||= {}), st);
                addStats(total, st);
            }
            players = Math.max(players, v.players || 0);
        }
        return { versions, levels, total, players };
    }

    // what a dust is worth in money, going by what the enchant upgrades cost
    const DUST_PRICE = (() => {
        let m = 0, d = 0;
        for (const e of DATA.enchantments) for (const l of e.levels) {
            if (l['money cost'] > 0 && l['dust cost'] > 0) { m += l['money cost']; d += l['dust cost']; }
        }
        return d ? m / d : 0;
    })();

    // one number per use to compare enchants of a type: mining income, or damage dealt + prevented
    const value = (type, st) =>
        type === 'pickaxe' ? (st.money || 0) + (st.dust || 0) * DUST_PRICE : (st.damage || 0) + (st.mitigated || 0);
    const rateOf = (type, st) => (st && st.uses ? value(type, st) / st.uses : null);

    // graded at the highest bought level with enough data (ascended isn't for sale)
    function gradeTarget(e, pool) {
        const levels = Object.keys(pool.levels).map(Number).filter((l) => l > 0 && l < ASCENDED).sort((a, b) => b - a);
        for (const l of levels) if ((pool.levels[l].uses || 0) >= MIN_USES[e.type]) return { level: l, stats: pool.levels[l] };
        return null;
    }
    const median = (xs) => {
        if (!xs.length) return null;
        const s = [...xs].sort((a, b) => a - b);
        const m = s.length >> 1;
        return s.length % 2 ? s[m] : (s[m - 1] + s[m]) / 2;
    };
    const LETTERS = [[2, 'S'], [1.4, 'A'], [0.8, 'B'], [0.5, 'C'], [0.25, 'D'], [0, 'F']];
    const GRADE_NOTE = {
        S: 'far above its peers: likely overtuned', A: 'above its peers', B: 'in line with its peers',
        C: 'below its peers', D: 'well below its peers', F: 'far below its peers: likely undertuned',
    };

    const gradeCache = {};
    function grades(period) {
        if (gradeCache[period]) return gradeCache[period];
        const rows = DATA.enchantments.map((e) => {
            const pool = pooled(e.enchantment, period);
            const target = gradeTarget(e, pool);
            return { e, pool, target, rate: target ? rateOf(e.type, target.stats) : null };
        });
        // peers: same type and rarity (falls back to the whole type with under 3 graded peers)
        const byGroup = {}, byType = {};
        for (const r of rows) if (r.rate > 0) {
            (byGroup[r.e.type + (r.e.ultimate ? '+' : '')] ||= []).push(r.rate);
            (byType[r.e.type] ||= []).push(r.rate);
        }
        const baseRates = {};
        for (const [type, cause] of Object.entries(BASE)) baseRates[type] = rateOf(type, pooled(cause, period).levels[0]);

        const out = {};
        for (const r of rows) {
            const group = byGroup[r.e.type + (r.e.ultimate ? '+' : '')] || [];
            const med = median(group.length >= 3 ? group : byType[r.e.type] || []);
            let letter = '?', note;
            if (!r.target) {
                const most = Math.max(0, ...Object.entries(r.pool.levels).filter(([l]) => +l < ASCENDED).map(([, st]) => st.uses || 0));
                note = most ? `not enough data: ${fmt(most)} / ${fmt(MIN_USES[r.e.type])} ${UNIT[r.e.type]} at one level` : 'no data yet';
            } else if (r.rate === 0) {
                if (r.target.stats.procs > 0) { letter = '–'; note = 'procs, but its effect isn\'t measured (utility or passive)'; }
                else { letter = 'F'; note = 'never procced'; }
            } else if (!med) {
                note = 'no peers to compare with';
            } else {
                const ratio = r.rate / med;
                letter = LETTERS.find(([min]) => ratio >= min)[1];
                note = `${+ratio.toFixed(2)}x its peers' median: ${GRADE_NOTE[letter]}`;
                r.ratio = ratio;
            }
            const base = baseRates[r.e.type];
            out[r.e.enchantment] = { ...r, letter, note, vsBase: r.rate != null && base ? r.rate / base : null };
        }
        return (gradeCache[period] = out);
    }

    const gradeBadge = (g) =>
        `<span class="grade ${/[SABCDF]/.test(g.letter) ? g.letter : 'none'}" title="${esc(g.note)}">${esc(g.letter)}</span>`;

    const fmt = (n) => {
        if (n == null || !isFinite(n)) return '–';
        const a = Math.abs(n);
        if (a >= 1e9) return `${+(n / 1e9).toFixed(2)}B`;
        if (a >= 1e6) return `${+(n / 1e6).toFixed(2)}M`;
        if (a >= 1e4) return `${+(n / 1e3).toFixed(1)}k`;
        if (a >= 100) return `${Math.round(n).toLocaleString()}`;
        return `${+n.toPrecision(3)}`;
    };
    const heart = () => ui('heart', '❤');
    const per = (st, key, n) => (st && st.uses ? ((st[key] || 0) / st.uses) * n : null);
    const date = (unix) => (unix ? new Date(unix * 1000).toLocaleDateString(undefined, { year: 'numeric', month: 'short', day: 'numeric' }) : '?');
    const pctChange = (now, before) => {
        if (now == null || before == null || !before) return '';
        const d = (now / before - 1) * 100;
        return `<span class="delta ${d >= 0 ? 'up' : 'down'}">${d >= 0 ? '+' : ''}${d.toFixed(0)}%</span>`;
    };
    // the headline number for a type, per n uses
    function valueText(type, st, n) {
        if (!st || !st.uses) return '–';
        if (type === 'pickaxe') return `${money(Math.round(per(st, 'money', n)))} · ${dust(+per(st, 'dust', n).toPrecision(3))}`;
        const dmg = per(st, 'damage', n), mit = per(st, 'mitigated', n);
        return [dmg ? `${fmt(dmg)}${heart()}` : '', mit ? `${fmt(mit)}${heart()} blocked` : ''].filter(Boolean).join(' · ') || `0${heart()}`;
    }

    // stats whose columns show in a level table, in this order. anything else is listed after
    const STAT_COLS = [['money', 'Money'], ['dust', 'Dust'], ['blocks', 'Blocks'], ['damage', 'Damage'], ['mitigated', 'Blocked'], ['kills', 'Kills'], ['beacons', 'Beacons']];

    function levelTable(e, pool, n) {
        const levels = Object.keys(pool.levels).map(Number).sort((a, b) => a - b);
        if (!levels.length) return '<p class="note">No data in this period.</p>';
        const present = new Set(levels.flatMap((l) => Object.keys(pool.levels[l])));
        const cols = STAT_COLS.filter(([k]) => present.has(k));
        const extra = [...present].filter((k) => k !== 'uses' && k !== 'procs' && !STAT_COLS.some(([c]) => c === k));
        const head = `<tr><th>Level</th><th class="num">${esc(UNIT[e.type] || 'uses')}</th><th class="num">Proc rate</th>${cols
            .map(([, label]) => `<th class="num">${label} / ${n}</th>`).join('')}${extra.map((k) => `<th class="num">${esc(k)}</th>`).join('')}</tr>`;
        const rows = levels.map((l) => {
            const st = pool.levels[l];
            const entry = l >= ASCENDED ? e.ascended : e.levels.find((x) => x.level === l);
            const expected = entry && entry.chance != null ? ` <span class="muted">/ ${pct(entry.chance)}</span>` : '';
            const procRate = st.uses && st.procs != null ? `${pct(st.procs / st.uses)}${expected}` : '–';
            return `<tr><td>${l >= ASCENDED ? '✦' : roman(l)}</td><td class="num">${fmt(st.uses || 0)}</td><td class="num">${procRate}</td>${cols
                .map(([k]) => `<td class="num">${k === 'money' ? money(Math.round(per(st, k, n))) : fmt(per(st, k, n))}</td>`).join('')}${extra
                .map((k) => `<td class="num">${fmt(st[k])}</td>`).join('')}</tr>`;
        });
        return `<table class="mtable"><thead>${head}</thead><tbody>${rows.join('')}</tbody></table>`;
    }

    const configNum = (v) => (v != null && v !== '' && !isNaN(+v) ? +(+v).toPrecision(4) : v);
    function versionList(id) {
        const vs = versionsOf(id);
        if (!vs.length) return '';
        const items = vs.map((v, i) => {
            const prev = vs[i - 1];
            let diff = '';
            if (prev) {
                const keys = [...new Set([...Object.keys(prev.config || {}), ...Object.keys(v.config || {})])].sort();
                const changed = keys.filter((k) => (prev.config || {})[k] !== (v.config || {})[k]);
                diff = changed.length
                    ? `<div class="diff">${changed.map((k) => `${esc(k)}: ${esc(configNum(prev.config[k]) ?? '–')} → <b>${esc(configNum(v.config[k]) ?? '–')}</b>`).join(' · ')}</div>`
                    : '';
            }
            const uses = Object.values(v.levels || {}).reduce((a, st) => a + (st.uses || 0), 0);
            return `<li><b>v${v.version}</b> <span class="muted">since ${date(v.started)} · ${esc(v.reason)} · ${fmt(uses)} uses · ${v.players || 0} players</span>${diff}</li>`;
        });
        return `<h3>Balance versions</h3><ul class="versions">${items.reverse().join('')}</ul>`;
    }

    function renderMetrics() {
        const box = $('#metrics');
        if (!MET) {
            box.innerHTML = '<p class="note">No metrics in this build. Run <code>/metrics export</code> in-game, then commit <code>pages/input/metrics.json</code>.</p>';
            return;
        }
        const n = +state.per;
        const compare = state.period === 'compare';
        const period = compare ? 'current' : state.period;
        const G = grades(period);
        const P = compare ? grades('previous') : null;

        // tiles: totals for the enchants in view, plus the baselines
        const list = DATA.enchantments.filter((e) => matches(e));
        const sum = {};
        for (const e of list) addStats(sum, G[e.enchantment].pool.total);
        const mining = pooled('mining', period).levels[0] || {};
        const melee = pooled('melee', period).levels[0] || {};
        const bow = pooled('bow', period).levels[0] || {};
        const tile = (label, big, sub = '') => `<div class="tile"><div class="label">${label}</div><div class="big">${big}</div><div class="sub">${sub}</div></div>`;
        const tiles = [
            tile('Money from enchants', money(Math.round(sum.money || 0)), `base mining ${money(Math.round(per(mining, 'money', n) || 0))} / ${n} blocks`),
            tile('Dust from enchants', dust(+(sum.dust || 0).toFixed(2)), `base mining ${fmt(per(mining, 'dust', n))} / ${n} blocks`),
            tile('Damage from enchants', `${fmt(sum.damage || 0)}${heart()}`, `melee ${fmt(per(melee, 'damage', n))}${heart()} / ${n} hits`),
            tile('Kills by enchants', fmt(sum.kills || 0), `melee ${fmt(melee.kills || 0)} · bow ${fmt(bow.kills || 0)}`),
            tile('Blocked by enchants', `${fmt(sum.mitigated || 0)}${heart()}`, 'damage taken off'),
            tile('Tracked', `${fmt(mining.uses || 0)} blocks`, `${fmt(melee.uses || 0)} hits · ${fmt(bow.uses || 0)} arrows`),
        ].join('');

        const SORTS_M = {
            grade: (a, b) => (b.ratio ?? -1) - (a.ratio ?? -1),
            value: (a, b) => (b.rate ?? -1) - (a.rate ?? -1),
            uses: (a, b) => (b.pool.total.uses || 0) - (a.pool.total.uses || 0),
            name: () => 0,
        };
        const rows = list.map((e) => G[e.enchantment]).sort((a, b) => SORTS_M[state.msort](a, b) || byName(a.e, b.e));

        const head = compare
            ? `<tr><th>Grade</th><th>Enchant</th><th class="num">Level</th><th class="num">Before / ${n}</th><th class="num">After / ${n}</th><th class="num">Change</th><th class="num">Uses before → after</th></tr>`
            : `<tr><th>Grade</th><th>Enchant</th><th class="num">Level</th><th class="num">Uses</th><th class="num">Proc rate</th><th class="num">Value / ${n} uses</th><th class="num">Kills / ${n}</th><th class="num">vs base</th><th class="num">Players</th><th class="num">Version</th></tr>`;
        const cols = compare ? 7 : 10;
        const body = rows.map((g) => {
            const e = g.e;
            const id = e.enchantment;
            const name = `<span class="name">${ui(e.type, '')}${esc(titleCase(id))}${e.ultimate ? '<span class="ultmark">★</span>' : ''}</span>`;
            const st = g.target ? g.target.stats : null;
            const lvl = g.target ? roman(g.target.level) : '–';
            let cells;
            if (compare) {
                const b = P[id];
                // the same level on both sides, so the change is the balance change, not a level mix
                const level = g.target ? g.target.level : b.target ? b.target.level : null;
                const before = level != null ? b.pool.levels[level] : null;
                const after = level != null ? g.pool.levels[level] : null;
                cells = `<td>${b ? gradeBadge(b) : ''} → ${gradeBadge(g)}</td><td>${name}</td><td class="num">${level != null ? roman(level) : '–'}</td>
                    <td class="num">${valueText(e.type, before, n)}</td><td class="num">${valueText(e.type, after, n)}</td>
                    <td class="num">${pctChange(rateOf(e.type, after), rateOf(e.type, before))}</td>
                    <td class="num">${fmt((before || {}).uses || 0)} → ${fmt((after || {}).uses || 0)}</td>`;
            } else {
                const version = versionsOf(id);
                cells = `<td>${gradeBadge(g)}</td><td>${name}</td><td class="num">${lvl}</td>
                    <td class="num">${fmt(g.pool.total.uses || 0)} <span class="muted">${esc(UNIT[e.type])}</span></td>
                    <td class="num">${st && st.uses ? pct((st.procs || 0) / st.uses) : '–'}</td>
                    <td class="num">${valueText(e.type, st, n)}</td>
                    <td class="num">${st && st.kills ? fmt(per(st, 'kills', n)) : '–'}</td>
                    <td class="num">${g.vsBase != null ? `+${+(g.vsBase * 100).toFixed(1)}%` : '–'}</td>
                    <td class="num">${g.pool.players || '–'}</td>
                    <td class="num">${version.length ? `v${version[version.length - 1].version}` : '–'}</td>`;
            }
            const open = state.open.has(id);
            const detail = open
                ? `<tr class="detail"><td colspan="${cols}"><p class="note">${esc(g.note)}</p><h3>By level (${compare ? 'after' : 'this period'})</h3>${levelTable(e, g.pool, n)}${
                    compare ? `<h3>By level (before)</h3>${levelTable(e, P[id].pool, n)}` : ''}${versionList(id)}</td></tr>`
                : '';
            return `<tr class="row${open ? ' open' : ''}" data-id="${esc(id)}">${cells}</tr>${detail}`;
        }).join('');

        box.innerHTML = `
            <div class="tiles">${tiles}</div>
            <div class="mhead"><h2>${list.length} enchantments</h2>
              <p class="note">Data from ${date(DATA.metrics.generated)} export · graded at the highest level with ${fmt(MIN_USES.pickaxe)}+ blocks or ${MIN_USES.sword}+ hits,
              against same-type peers (ultimates vs ultimates) · dust valued at ${money(+DUST_PRICE.toFixed(2))} · click a row for details</p></div>
            <table class="mtable"><thead>${head}</thead><tbody>${body || `<tr><td colspan="${cols}" class="muted">No enchantments match.</td></tr>`}</tbody></table>`;
    }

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

        return `<article class="card ${e.type}${e.ultimate ? ' ultimate' : ''}${isAscended ? ' ascended' : ''}" data-id="${esc(e.enchantment)}">
            <div class="card-head">
                <h2>${esc(titleCase(e.enchantment))}</h2>
                <div class="badges">
                    ${MET ? gradeBadge(grades('current')[e.enchantment]) : ''}
                    ${e.ultimate ? '<span class="badge ult">★ Ultimate</span>' : ''}
                    <span class="badge">${ui(e.type, '')}${esc(titleCase(e.type))}</span>
                </div>
            </div>
            <div class="levels">${buttons}</div>
            <p class="desc">${describe(entry.description)}</p>
            ${stats.length ? `<div class="stats">${stats.map(([k, label, v]) => `<span class="stat">${ui(k, '')}<span class="label">${label}</span><b>${v}</b></span>`).join('')}</div>` : ''}
            ${cost}
        </article>`;
    }

    const searchText = (e) => (titleCase(e.enchantment) + ' ' + [...e.levels, e.ascended].filter(Boolean).map((l) => l.description).join(' ')).toLowerCase().replace(/_/g, ' ');
    const matches = (e, ignoreType) =>
        (ignoreType || state.type === 'all' || e.type === state.type) &&
        (!state.ultimate || e.ultimate) &&
        (!state.query || searchText(e).includes(state.query));

    function render() {
        $('#types').innerHTML = TYPES.map(([key, label]) => {
            const n = DATA.enchantments.filter((e) => (key === 'all' || e.type === key) && matches(e, true)).length;
            return `<button class="chip${state.type === key ? ' on' : ''}" data-type="${key}">${key !== 'all' ? ui(key, '') : ''}${label}<span class="count">${n}</span></button>`;
        }).join('');

        for (const b of document.querySelectorAll('#views [data-view]')) b.classList.toggle('on', b.dataset.view === state.view);
        for (const el of document.querySelectorAll('[data-for]')) el.hidden = el.dataset.for !== state.view;
        const metrics = state.view === 'metrics';
        $('#grid').hidden = metrics;
        $('#metrics').hidden = !metrics;
        if (metrics) {
            $('#empty').hidden = true;
            renderMetrics();
            return;
        }
        const list = sorted(DATA.enchantments.filter((e) => matches(e)));
        $('#grid').innerHTML = list.map(card).join('');
        $('#empty').hidden = list.length > 0;
    }

    $('#views').addEventListener('click', (ev) => {
        const b = ev.target.closest('[data-view]');
        if (!b) return;
        state.view = b.dataset.view;
        history.replaceState(null, '', state.view === 'metrics' ? '#metrics' : location.pathname + location.search);
        render();
    });
    for (const key of ['period', 'per', 'msort']) {
        $('#' + key).value = state[key];
        $('#' + key).addEventListener('change', (ev) => {
            state[key] = ev.target.value;
            store.set(key, state[key]);
            render();
        });
    }
    $('#metrics').addEventListener('click', (ev) => {
        const row = ev.target.closest('tr.row');
        if (!row) return;
        const id = row.dataset.id;
        if (state.open.has(id)) state.open.delete(id);
        else state.open.add(id);
        renderMetrics();
    });

    $('#search').addEventListener('input', (ev) => {
        state.query = ev.target.value.trim().toLowerCase();
        render();
    });
    $('#ultimate').addEventListener('change', (ev) => {
        state.ultimate = ev.target.checked;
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

    $('#foot').textContent = `${DATA.enchantments.length} enchantments · generated ${new Date(DATA.generated).toLocaleString()}` +
        (MET ? ` · metrics exported ${new Date(MET.generated * 1000).toLocaleString()}` : '');
    render();
}

build();
