// the enchantment viewer. the beans plugin serves this and the live data at api/data
(async function () {
    const load = async () => {
        const response = await fetch('api/data', { cache: 'no-store' });
        if (!response.ok) throw new Error(response.status);
        return response.json();
    };
    let DATA;
    try {
        DATA = await load();
    } catch {
        document.querySelector('#empty').hidden = false;
        document.querySelector('#empty').textContent = "Couldn't reach the server. Try again in a bit.";
        return;
    }

    const TYPES = [['all', 'All'], ['pickaxe', 'Pickaxe'], ['sword', 'Sword'], ['armor', 'Armor'], ['bow', 'Bow']];
    const store = {
        get: (k) => { try { return localStorage.getItem(k); } catch { return null; } },
        set: (k, v) => { try { localStorage.setItem(k, v); } catch {} },
    };
    const state = {
        type: 'all', query: '', rarities: new Set(['common', 'legendary', 'ultimate']), level: {}, sort: store.get('sort') || 'rarity-desc',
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
    let byId = new Map(DATA.enchantments.map((e) => [e.enchantment, e]));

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

    // \u0001 to \u0002 stays on one line: a sprite with what touches it, and short (...) whole
    const touching = (text) => text.replace(/\S*\{[a-z0-9_:]+\}\S*/g, '\u0001$&\u0002');
    const together = (text) => {
        let out = '', from = 0;
        for (const m of text.matchAll(/[^\s()]*\([^()\n]+\)[^\s()]*/g)) {
            if (m[0].replace(/\{[^}]*\}/g, 'xx').length > 32) continue;
            out += touching(text.slice(from, m.index)) + `\u0001${m[0]}\u0002`;
            from = m.index + m[0].length;
        }
        return out + touching(text.slice(from));
    };

    const describe = (text) =>
        together(esc(text))
            .replace(/\{([a-z0-9_]+)(?::(\d+))?\}/g, (_, name, amp) => token(name, amp))
            .replace(/(^|[\s(\-$\u0001])(\d+(?:\.\d+)?(?:%|m|s|x|k|M)?)(?=[\s,.)/<\u0002]|$)/gm, '$1<span class="num">$2</span>')
            .replace(/\u0001/g, '<span class="keep">')
            .replace(/\u0002/g, '</span>')
            // ultimates can have more than one line
            .replace(/\n/g, '<br>');

    const dust = (n) => `${DATA.effects.dust ? sprites(DATA.effects.dust.sprites, 'dust') : 'dust '}${n.toLocaleString()}`;

    // the slots it takes on an item's enchant grid, drawn small, with how many
    function shapeGrid(shape) {
        const rows = String(shape || 'x').split('/');
        const width = Math.max(...rows.map((r) => r.length));
        let cells = '', count = 0;
        for (const row of rows) {
            for (let x = 0; x < width; x++) {
                const on = row[x] === 'x';
                if (on) count++;
                cells += `<i${on ? ' class="on"' : ''}></i>`;
            }
        }
        return `<span class="shape" style="grid-template-columns:repeat(${width},7px)" title="${count} slot${count === 1 ? '' : 's'}">${cells}</span> ${count}`;
    }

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
        stats.push(['shape', 'Shape', shapeGrid(e.shape)]);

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
                <h2><a class="name" href="/enchantments/${esc(e.enchantment)}" title="Copy a link to this">${esc(titleCase(e.enchantment))}</a></h2>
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
    $('#sort').value = SORTS[state.sort] ? state.sort : 'rarity-desc';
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

    // /enchantments/<id> scrolls to that card, clearing filters that hide it
    function focusCard() {
        const id = (location.pathname.match(/^\/enchantments\/([a-z0-9_]+)/) || [])[1];
        if (!id || !byId.has(id)) return;
        if (!document.querySelector(`.card[data-id="${id}"]`)) {
            Object.assign(state, { type: 'all', query: '', rarities: new Set(['common', 'legendary', 'ultimate']) });
            $('#search').value = '';
            for (const box of document.querySelectorAll('#rarities input')) box.checked = true;
            render();
        }
        const el = document.querySelector(`.card[data-id="${id}"]`);
        el.scrollIntoView({ block: 'center' });
        el.classList.remove('focus');
        void el.offsetWidth;
        el.classList.add('focus');
    }
    window.addEventListener('route', focusCard);
    window.addEventListener('popstate', focusCard);
    $('#grid').addEventListener('click', (ev) => {
        const name = ev.target.closest('a.name');
        if (name) navigator.clipboard?.writeText(location.origin + name.getAttribute('href'));
    });

    const foot = () => {
        $('#foot').textContent = `${DATA.enchantments.length} enchantments · live from the server · updated ${new Date(DATA.generated).toLocaleTimeString()}`;
    };
    foot();
    render();
    focusCard();

    // wielders, stats and descriptions change on the server: check now and then, redraw when they do
    setInterval(async () => {
        if (document.hidden) return;
        try {
            const next = await load();
            if (next.hash === DATA.hash) return;
            DATA = next;
            byId = new Map(DATA.enchantments.map((e) => [e.enchantment, e]));
            foot();
            render();
        } catch {}
    }, 20000);
})();
