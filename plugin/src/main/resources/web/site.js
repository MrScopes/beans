// the site around the enchantment explorer: pages, live status from api/status, player profiles
(function () {
    const $ = (s) => document.querySelector(s);
    const esc = (s) => String(s ?? '').replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[c]);
    const view = $('#view');
    const explorer = $('#page-enchantments');
    let status = null;
    // who's signed in
    let me = null;
    let route = [];

    const avatar = (uuid, size = 32) => `<img class="avatar" src="https://mc-heads.net/avatar/${esc(uuid)}/${size}" width="${size}" height="${size}" loading="lazy" alt="" onerror="this.onerror=null;this.src='https://mc-heads.net/avatar/MHF_Steve/${size}'">`;
    const playerLink = (name, uuid, extra = '') =>
        `<a class="player" href="/player/${encodeURIComponent(name)}">${uuid ? avatar(uuid, 24) : ''}<span>${esc(name)}</span>${extra}</a>`;
    const titleCase = (id) => String(id).split(/[_ ]+/).map((w) => w.charAt(0).toUpperCase() + w.slice(1)).join(' ');

    function left(seconds) {
        seconds = Math.max(0, Math.floor(seconds));
        const d = Math.floor(seconds / 86400), h = Math.floor((seconds % 86400) / 3600), m = Math.floor((seconds % 3600) / 60), s = seconds % 60;
        if (d) return `${d}d ${h}h`;
        if (h) return `${h}h ${m}m`;
        if (m) return `${m}m ${s}s`;
        return `${s}s`;
    }
    function ago(ms) {
        const s = (Date.now() - ms) / 1000;
        if (s < 90) return 'just now';
        if (s < 3600) return `${Math.round(s / 60)} minutes ago`;
        if (s < 86400) return `${Math.round(s / 3600)} hours ago`;
        return `${Math.round(s / 86400)} days ago`;
    }

    // ---------- discord markdown, for changelog posts ----------

    function inline(text) {
        const held = [];
        const hold = (html) => `\u0000${held.push(html) - 1}\u0000`;
        let t = esc(text);
        t = t.replace(/`([^`]+)`/g, (_, c) => hold(`<code>${c}</code>`));
        t = t.replace(/&lt;(a?):(\w+):(\d+)&gt;/g, (_, a, name, id) =>
            hold(`<img class="emoji" src="https://cdn.discordapp.com/emojis/${id}.${a ? 'gif' : 'png'}" alt=":${name}:" title=":${name}:">`));
        t = t.replace(/&lt;t:(\d+)(?::\w)?&gt;/g, (_, unix) => hold(new Date(unix * 1000).toLocaleDateString()));
        t = t.replace(/\[([^\]]+)\]\((https?:\/\/[^)\s]+)\)/g, (_, label, url) => hold(`<a href="${url}" target="_blank" rel="noopener">${label}</a>`));
        t = t.replace(/(https?:\/\/[^\s<]+)/g, (url) => hold(`<a href="${url}" target="_blank" rel="noopener">${url}</a>`));
        t = t.replace(/\|\|(.+?)\|\|/g, '<span class="spoiler" tabindex="0">$1</span>')
            .replace(/\*\*\*(.+?)\*\*\*/g, '<b><i>$1</i></b>')
            .replace(/\*\*(.+?)\*\*/g, '<b>$1</b>')
            .replace(/__(.+?)__/g, '<u>$1</u>')
            .replace(/(^|[^\w*])\*(?!\s)(.+?)(?<!\s)\*(?![\w*])/g, '$1<i>$2</i>')
            .replace(/(^|[^\w])_(?!\s)(.+?)(?<!\s)_(?!\w)/g, '$1<i>$2</i>')
            .replace(/~~(.+?)~~/g, '<s>$1</s>');
        return t.replace(/\u0000(\d+)\u0000/g, (_, i) => held[+i]);
    }

    function markdown(raw) {
        const lines = String(raw).split(/\r?\n/);
        let html = '';
        let list = null;
        // how far each open level is indented: an item 2+ spaces deeper than the last starts another one
        let levels = [0];
        const close = () => { if (list) { html += '</ul>'; list = null; } levels = [0]; };
        for (const line of lines) {
            let m;
            if (!line.trim()) { close(); continue; }
            if ((m = line.match(/^(\s*)[-*+]\s+(.*)$/))) {
                if (!list) { html += '<ul>'; list = true; }
                const indent = m[1].replace(/\t/g, '    ').length;
                while (levels.length > 1 && indent < levels.at(-1)) levels.pop();
                if (indent >= levels.at(-1) + 2) levels.push(indent);
                const depth = levels.length - 1;
                html += `<li${depth ? ` class="sub" style="--depth:${depth}"` : ''}>${inline(m[2])}</li>`;
                continue;
            }
            close();
            if ((m = line.match(/^(#{1,3})\s+(.*)$/))) html += `<h${m[1].length + 2}>${inline(m[2])}</h${m[1].length + 2}>`;
            else if ((m = line.match(/^-#\s+(.*)$/))) html += `<p class="small muted">${inline(m[1])}</p>`;
            else if ((m = line.match(/^>+\s?(.*)$/))) html += `<blockquote>${inline(m[1])}</blockquote>`;
            else html += `<p>${inline(line.trim())}</p>`;
        }
        close();
        return html;
    }

    // ---------- pages ----------

    function giveawayCard(g) {
        return `<article class="panel giveaway">
            <div class="row between"><h3>🎉 ${esc(g.title)}</h3><span class="pill">#${esc(g.id)}</span></div>
            ${g.prize ? `<p class="prize">${esc(g.prize)}</p>` : ''}
            ${g.item ? `<div class="gw-item"><div class="muted small">Item${g.winners > 1 ? ' (first winner)' : ''}</div>
                <b>${esc(g.item[0])}</b>${g.item.slice(1).map((line) => `<div class="lore">${esc(line)}</div>`).join('')}</div>` : ''}
            <div class="facts">
                <span><span class="muted">Ends in</span> <b data-ends="${g.ends}">${left(g.ends - Date.now() / 1000)}</b></span>
                <span><span class="muted">Winners</span> <b>${g.winners}</b></span>
                <span><span class="muted">Entries</span> <b>${g.entries}</b></span>
            </div>
            ${giveawayAction(g)}
            <p class="muted small">Or enter with <code>/giveaway</code> in game, or the button in our Discord. You need a linked account (<code>/link</code>).</p>
        </article>`;
    }

    // enter / leave, for whoever's signed in
    function giveawayAction(g) {
        if (!me || !me.enabled) return '';
        if (!me.name) return '<div class="gw-action"><a class="button small discord" href="login">Sign in to enter</a></div>';
        const entered = (me.giveaways || []).includes(String(g.id));
        return `<div class="gw-action">
            ${entered
                ? `<span class="pill on">You're in</span><button class="button small danger" data-giveaway="${esc(g.id)}" data-action="leave">Leave</button>`
                : `<button class="button small enter" data-giveaway="${esc(g.id)}" data-action="enter">🎉 Enter as ${esc(me.name)}</button>`}
            <span class="gw-message muted small"></span>
        </div>`;
    }

    // ---------- patches ----------

    // everything a reward can give: its name in the data, and what it's called
    const GIVES = [['beacons', 'beacon'], ['spins', 'wheel spin'], ['super spins', 'super spin']];
    const spanOf = (seconds) => (!seconds ? '' : seconds % 86400 === 0 ? `${seconds / 86400}d` : seconds % 3600 === 0 ? `${seconds / 3600}h` : `${Math.floor(seconds / 60)}m`);
    // "stone_cannon" and "stone cannon" are both Stone Cannon
    const enchantName = (id) => titleCase(String(id).trim().toLowerCase().replace(/-/g, ' '));

    // each reward with what it takes to claim it
    function patchRewards(c) {
        if (!c.rewards?.length) return '';
        const until = c.window ? c.released + c.window : 0;
        return `<div class="patch-rewards"><h4>Rewards</h4>${c.rewards.map((r) => {
            const gives = GIVES.filter(([key]) => +r[key] > 0).map(([key, name]) => `${(+r[key]).toLocaleString()} ${name}${+r[key] === 1 ? '' : 's'}`).join(', ');
            const needs = [];
            if (+r.level > 0) needs.push(`<b>Level ${esc(+r.level)}</b>`);
            if (String(r.enchantment ?? '').trim()) needs.push(`<b>${esc(enchantName(r.enchantment))}</b>`);
            return `<div class="patch-reward"><span class="gives">✦ ${esc(gives || 'Nothing yet')}</span>
                <span class="muted small">${needs.length ? `Requires ${needs.join(' and ')}` : 'No requirements'}</span></div>`;
        }).join('')}
            <p class="muted small">${until && until * 1000 < Date.now() ? 'The time to claim them is over.'
                : `Claim in game with <code>/changelog</code>${until ? ` until ${new Date(until * 1000).toLocaleString([], { dateStyle: 'medium', timeStyle: 'short' })}` : ''}`}</p></div>`;
    }

    // what's in the editor, as it's typed: {path, editing, number, title, body, window, rewards}
    let draft = null;
    const DRAFT = 'patch-draft';
    const keepDraft = () => { if (!draft.editing) try { localStorage.setItem(DRAFT, JSON.stringify(draft)); } catch {} };

    // a new patch (or the one they left unfinished), or one that's out
    function startDraft(number) {
        if (number) {
            const c = status.changelog.find((x) => String(x.version) === number);
            if (!c) return null;
            return { editing: true, number, title: c.title || '', body: c.raw, window: spanOf(c.window), released: c.released, rewards: c.rewards.map((r) => ({ ...r })) };
        }
        try {
            const saved = JSON.parse(localStorage.getItem(DRAFT));
            if (saved && Array.isArray(saved.rewards)) return saved;
        } catch {}
        return { editing: false, number: String((status.changelog[0]?.version || 0) + 1), title: '', body: '', window: '7d', rewards: [] };
    }

    function rewardRow(r, i) {
        const field = (key, label, extra = 'inputmode="numeric" placeholder="0"') =>
            `<label>${label}<input data-reward="${i}" data-key="${key}" value="${esc(+r[key] === 0 ? '' : r[key])}" ${extra}></label>`;
        return `<div class="reward-row">
            <div class="row between"><b>Reward ${i + 1}</b><button type="button" class="button small danger" data-remove="${i}">Remove</button></div>
            <div class="fields">${field('beacons', 'Beacons')}${field('spins', 'Wheel spins')}${field('super spins', 'Super spins')}</div>
            <div class="fields">${field('level', 'Requires level')}${field('enchantment', 'Requires enchantment', 'list="enchant-list" placeholder="None"')}</div>
        </div>`;
    }

    // the typed window ("7d", "12h") in seconds, for the preview: the server has the real say
    function spanSeconds(text) {
        const units = { w: 604800, d: 86400, h: 3600, m: 60 };
        let total = 0;
        for (const [, n, unit] of String(text).toLowerCase().matchAll(/(\d+)\s*([wdhm])/g)) total += n * units[unit];
        return total;
    }

    function drawPreview() {
        const released = draft.editing ? draft.released : Math.floor(Date.now() / 1000);
        $('#patch-preview').innerHTML = changelogEntry({
            version: draft.number || '?', title: draft.title, raw: draft.body || '*Nothing written yet.*', rewards: draft.rewards,
            window: spanSeconds(draft.window), released, date: new Date(released * 1000).toLocaleDateString('en-US', { dateStyle: 'long' }),
        }, true, false);
    }
    const drawRewards = () => { $('#patch-rewards').innerHTML = draft.rewards.map(rewardRow).join(''); };

    let enchantIds = null;
    async function loadEnchants() {
        try {
            enchantIds ||= [...new Set((await (await fetch('api/data')).json()).enchantments.map((e) => e.enchantment))].sort();
            const list = $('#enchant-list');
            if (list) list.innerHTML = enchantIds.map((id) => `<option value="${esc(id)}">`).join('');
        } catch {}
    }

    // drawn once per visit: the 15 second refresh leaves what's being typed alone
    function patchEditor(number) {
        const path = location.pathname;
        if (draft?.path === path && $('#patch-form')) return null;
        draft = startDraft(number);
        if (!draft) return `<section class="panel center"><h2>Patch ${esc(number)} isn't out</h2><p><a href="/changelog">Back to the changelog</a></p></section>`;
        draft.path = path;
        view.innerHTML = `<h1 class="page-title">${draft.editing ? `Edit Patch ${esc(number)}` : 'New patch'}</h1>
            <div class="patch-editor">
                <form id="patch-form" class="panel" autocomplete="off">
                    <div class="fields">
                        ${draft.editing ? '' : `<label class="narrow">Patch<input data-field="number" inputmode="numeric" value="${esc(draft.number)}"></label>`}
                        <label class="wide">Title<input data-field="title" maxlength="200" placeholder="Optional" value="${esc(draft.title)}"></label>
                    </div>
                    <label>What changed<textarea data-field="body" rows="12" maxlength="4000" placeholder="## New&#10;- **Bold**, lists and headings work like in Discord">${esc(draft.body)}</textarea></label>
                    <div id="patch-rewards"></div>
                    <button type="button" class="button small" id="add-reward">+ Add reward</button>
                    <label class="window">Time to claim<input data-field="window" placeholder="No limit" value="${esc(draft.window)}"></label>
                    <div class="row wrap">
                        <button type="button" class="button enter" id="patch-send">${draft.editing ? 'Save changes' : 'Release'}</button>
                        <a class="button" href="/changelog">Back</a>
                        ${draft.editing ? '<button type="button" class="button danger" id="patch-delete">Delete</button>' : ''}
                        <span id="patch-message" role="status"></span>
                    </div>
                    <datalist id="enchant-list"></datalist>
                </form>
                <div id="patch-preview"></div>
            </div>`;
        drawRewards();
        drawPreview();
        loadEnchants();
        return null;
    }

    async function sendPatch(button, remove) {
        const message = $('#patch-message');
        const sent = draft;
        button.disabled = true;
        message.textContent = '';
        try {
            const { editing, number, title, body, window: time, rewards } = sent;
            const text = (r) => Object.fromEntries(Object.entries(r).map(([key, value]) => [key, String(value)]));
            const response = await fetch('api/patch', {
                method: 'POST', headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify(remove ? { delete: true, number } : { editing, number, title, body, window: time, rewards: rewards.map(text) }),
            });
            const result = response.ok ? await response.json()
                : { message: response.status === 401 ? 'Sign in again to do that.' : response.status === 403 ? 'Only admins can do that.' : "That didn't go through. Try again." };
            if (result.ok) {
                if (!editing) try { localStorage.removeItem(DRAFT); } catch {}
                draft = null;
                await refresh();
                go('/changelog');
                return;
            }
            message.textContent = result.message;
        } catch {
            message.textContent = "Couldn't reach the server.";
        }
        button.disabled = false;
    }

    document.addEventListener('input', (ev) => {
        if (!draft || !ev.target.closest('#patch-form')) return;
        const { field, reward, key } = ev.target.dataset;
        if (field) draft[field] = ev.target.value;
        else if (key) draft.rewards[+reward][key] = ev.target.value;
        keepDraft();
        drawPreview();
    });
    document.addEventListener('submit', (ev) => { if (ev.target.id === 'patch-form') ev.preventDefault(); });
    document.addEventListener('click', (ev) => {
        if (!draft || !ev.target.closest('#patch-form')) return;
        const remove = ev.target.closest('[data-remove]');
        if (ev.target.closest('#patch-send')) { sendPatch(ev.target.closest('#patch-send')); return; }
        if (ev.target.closest('#patch-delete')) {
            if (confirm(`Delete Patch ${draft.number}? Its Discord post and unclaimed rewards go too.`)) sendPatch(ev.target.closest('#patch-delete'), true);
            return;
        }
        if (remove) draft.rewards.splice(+remove.dataset.remove, 1);
        else if (ev.target.closest('#add-reward')) draft.rewards.push({});
        else return;
        keepDraft();
        drawRewards();
        drawPreview();
    });

    function changelogEntry(c, open, edit = true) {
        return `<article class="panel changelog">
            <div class="row between"><h3>Patch ${esc(c.version)}${c.title ? ` <span class="muted">· ${esc(c.title)}</span>` : ''}</h3><span class="row"><span class="muted small">${esc(c.date)}</span>${edit && open && me?.admin ? `<a class="button small" href="/changelog/edit/${esc(c.version)}">Edit</a>` : ''}</span></div>
            <div class="md${open ? '' : ' clamp'}">${markdown(c.raw)}</div>
            ${patchRewards(c)}
        </article>`;
    }

    const pages = {
        home() {
            if (!status) return loading();
            const s = status.server;
            const latest = status.changelog[0];
            return `<section class="hero">
                    <h1>beans</h1>
                    <p class="muted">Mine, fight and level up with 100+ custom enchants.</p>
                    <div class="row wrap center">
                        <button class="address" data-copy="${esc(s.address)}" title="Click to copy">${esc(s.address)}<span class="small muted"> · click to copy</span></button>
                        ${s.discord ? `<a class="button discord" href="${esc(s.discord)}" target="_blank" rel="noopener">Join our Discord</a>` : ''}
                        <a class="button store" href="https://store.mrscopes.us" target="_blank" rel="noopener">Store</a>
                    </div>
                </section>
                <section class="tiles">
                    <div class="tile"><b>${status.online.length}<span class="muted small"> / ${s.max}</span></b><span class="muted">online now</span></div>
                    <div class="tile"><b>${(s.players || 0).toLocaleString()}</b><span class="muted">players have joined</span></div>
                    <a class="tile" href="/giveaways"><b>${status.giveaways.length}</b><span class="muted">giveaway${status.giveaways.length === 1 ? '' : 's'} running</span></a>
                    <a class="tile" href="/changelog"><b>${latest ? 'Patch ' + esc(latest.version) : '—'}</b><span class="muted">latest update</span></a>
                    <a class="tile" href="/enchantments"><b>✦</b><span class="muted">browse enchantments</span></a>
                </section>
                <section class="panel">
                    <h2>Online <span class="muted">${status.online.length}/${s.max}</span></h2>
                    ${status.online.length
                        ? `<div class="players">${status.online.map((p) => playerLink(p.name, p.uuid, `<span class="muted small">Lv ${p.level}</span>`)).join('')}</div>`
                        : '<p class="muted">Nobody right now. Be the first!</p>'}
                </section>
                ${status.ultimates?.length ? `<h2 class="section">Ultimates <span class="muted small">one of each on the server</span></h2>
                    <div class="ults">${status.ultimates.map((u) => `<div class="ult-card" style="--ench:${/^#[0-9a-f]{6}$/i.test(u.color || '') ? u.color : '#ff3b3b'}">
                        <b>✦ ${esc(titleCase(u.id))}</b>
                        ${u.wielder ? playerLink(u.wielder, u.uuid) : '<span class="muted small">Unclaimed: still in the pool</span>'}
                    </div>`).join('')}</div>` : ''}
                ${status.giveaways.length ? `<h2 class="section">Giveaways</h2><div class="cards">${status.giveaways.map(giveawayCard).join('')}</div>` : ''}
                ${latest ? `<h2 class="section">Latest update</h2>${changelogEntry(latest, false)}<p><a href="/changelog">Every update →</a></p>` : ''}`;
        },

        leaderboards() {
            if (!status) return loading();
            if (!status.leaderboards.length) return '<p class="muted center">No leaderboards yet.</p>';
            return `<h1 class="page-title">Leaderboards</h1><div class="cards boards">${status.leaderboards.map((b) => `
                <article class="panel board" style="--accent:${esc(b.accent)}">
                    <h3>${esc(b.title)}</h3>
                    <ol>${b.rows.map((r) => `<li><span class="rank r${r.rank}">${r.rank}</span>${
                        r.name ? `${playerLink(r.name, r.uuid)}<b class="value">${esc(r.value)}</b>` : `<span class="line">${esc(r.text)}</span>`
                    }</li>`).join('') || '<li class="muted">Nobody yet.</li>'}</ol>
                </article>`).join('')}</div>`;
        },

        giveaways() {
            if (!status) return loading();
            return `<h1 class="page-title">Giveaways</h1>${status.giveaways.length
                ? `<div class="cards">${status.giveaways.map(giveawayCard).join('')}</div>`
                : '<section class="panel center"><p>No giveaways right now.</p><p class="muted">They\'re announced in game and in our Discord. Link your account with <code>/link</code> so you can enter.</p></section>'}`;
        },

        changelog(action, number) {
            if (!status || (action && !me)) return loading();
            if (action && me.admin) return patchEditor(action === 'edit' ? number : '');
            if (action) return '<section class="panel center"><h2>Only admins can write patches</h2><p><a href="/changelog">Back to the changelog</a></p></section>';
            return `<div class="row between"><h1 class="page-title">Changelog</h1>${me?.admin ? '<a class="button small enter" href="/changelog/new">New patch</a>' : ''}</div>${status.changelog.length
                ? status.changelog.map((c, i) => changelogEntry(c, true)).join('')
                : '<p class="muted center">No updates posted yet.</p>'}`;
        },

        account() {
            if (!me) return loading();
            if (!me.name) {
                return `<section class="panel center account">
                    <h1>Your account</h1>
                    <p class="muted">Sign in with the Discord account you linked in game.</p>
                    ${me.enabled ? '<a class="button discord" href="login">Sign in with Discord</a>' : '<p class="muted">Signing in isn\'t set up yet.</p>'}
                    <p class="muted small">Not linked yet? Join <b>${esc(status?.server.address || 'the server')}</b> and run <code>/link</code>.</p>
                </section>`;
            }
            const discordAvatar = me.discord.avatar
                ? `<img class="avatar" src="${esc(me.discord.avatar)}" width="48" height="48" alt="">`
                : '<span class="avatar blank"></span>';
            return `<section class="panel account">
                <h1>Your account</h1>
                <div class="accounts">
                    <div class="account-card">
                        <img class="body" src="https://mc-heads.net/body/${esc(me.uuid)}/90" alt="" onerror="this.onerror=null;this.src='https://mc-heads.net/body/MHF_Steve/90'">
                        <div><div class="muted small">Minecraft</div><b>${esc(me.name)}</b>
                        <p><a class="button small" href="/player/${encodeURIComponent(me.name)}">View your profile</a></p></div>
                    </div>
                    <div class="account-card">
                        ${discordAvatar}
                        <div><div class="muted small">Discord</div><b>${esc(me.discord.name)}</b>
                        <p><button class="button small danger" id="unlink">Unlink Discord</button></p></div>
                    </div>
                </div>
                <form method="post" action="logout"><button class="button">Sign out</button></form>
            </section>`;
        },

        player(name) {
            view.innerHTML = loading();
            fetch(`api/player?name=${encodeURIComponent(name)}`, { cache: 'no-store' })
                .then((r) => (r.ok ? r.json() : null))
                .then((p) => {
                    if (route[0] !== 'player') return;
                    if (!p) {
                        view.innerHTML = `<section class="panel center"><h2>No player named ${esc(name)}</h2><p class="muted">They haven't played here (or the name is spelled differently).</p></section>`;
                        return;
                    }
                    view.innerHTML = `<section class="panel profile">
                        <img class="body" src="https://mc-heads.net/body/${esc(p.uuid)}/120" alt="" onerror="this.onerror=null;this.src='https://mc-heads.net/body/MHF_Steve/120'">
                        <div>
                            <h1>${esc(p.name)} ${p.online ? '<span class="pill on">online</span>' : ''} ${me?.uuid === p.uuid ? '<a class="pill" href="/account">you</a>' : ''}</h1>
                            <div class="facts">
                                <span><span class="muted">Level</span> <b>${p.level}</b></span>
                                <span><span class="muted">Rank</span> <b>${esc(titleCase(p.rank))}</b></span>
                                ${p.clan ? `<span><span class="muted">Clan</span> <b>${esc(p.clan)}</b></span>` : ''}
                                <span><span class="muted">Discord</span> <b>${p.linked ? 'linked' : 'not linked'}</b></span>
                            </div>
                            <p class="muted small">Joined ${new Date(p.firstPlayed).toLocaleDateString()} · ${p.online ? 'playing now' : `last seen ${ago(p.lastSeen)}`}</p>
                            ${p.ultimates.length ? `<p>Wields ${p.ultimates.map((u) => `<a class="pill ult" href="/enchantments/${esc(u)}">✦ ${esc(titleCase(u))}</a>`).join(' ')}</p>` : ''}
                        </div>
                    </section>
                    <section class="panel"><h2>Stats</h2><div class="ranks">${[
                        ['Money', '$' + num(p.stats.money)], ['Dust', num(p.stats.dust)], ['Blocks mined', num(p.stats.blocks)],
                        ['Kills', num(p.stats.kills)], ['Deaths', num(p.stats.deaths)],
                        ['K/D', p.stats.deaths ? (p.stats.kills / p.stats.deaths).toFixed(2) : num(p.stats.kills)],
                        ['Trophies', num(p.stats.trophies)], ['Bounty', '$' + num(p.stats.bounty)], ['Playtime', hours(p.stats.playtime)],
                    ].map(([label, value]) => `<div class="tile"><b>${esc(value)}</b><span class="muted">${label}</span></div>`).join('')}</div></section>
                    ${p.leaderboards.length ? `<section class="panel"><h2>Leaderboards</h2><div class="ranks">${p.leaderboards.map((b) =>
                        `<div class="tile"><b>#${b.rank}</b><span>${esc(b.title)}</span><span class="muted small">${esc(b.value)}</span></div>`).join('')}</div></section>` : ''}
                    ${p.punishments ? punishments(p.punishments) : ''}`;
                })
                .catch(() => { view.innerHTML = '<p class="muted center">Couldn\'t reach the server.</p>'; });
            return null;
        },
    };

    // only sent to signed in staff
    const when = (millis) => (millis ? new Date(millis).toLocaleString() : '?');
    const punishments = (pun) => `<section class="panel"><h2>Punishments <span class="muted small">staff only</span></h2>
        <h3>Active</h3>
        ${pun.active.length ? pun.active.map((a) => `<div class="punish active">
            <b>${esc(a.type)}</b> <span>${esc(a.reason)}</span>
            <span class="muted small">by ${esc(a.by)} · ${when(a.at)} · ${a.until === -1 ? 'forever' : `until ${when(a.until)}`}</span></div>`).join('')
            : '<p class="muted">Nothing active.</p>'}
        <h3>History <span class="muted small">${pun.history.length}</span></h3>
        ${pun.history.length ? pun.history.map((h) => `<div class="punish">
            <b>${esc(h.type)}</b> <span>${esc(h.reason)}</span>
            <span class="muted small">by ${esc(h.by)} · ${when(h.at)}${h.duration && h.duration !== 'N/A' ? ` · ${esc(h.duration)}` : ''}</span></div>`).join('')
            : '<p class="muted">Clean record.</p>'}
    </section>`;

    const loading = () => '<p class="muted center">Loading…</p>';
    const num = (n) => {
        n = +n || 0;
        if (Math.abs(n) >= 1e9) return `${+(n / 1e9).toFixed(2)}B`;
        if (Math.abs(n) >= 1e6) return `${+(n / 1e6).toFixed(2)}M`;
        if (Math.abs(n) >= 1e4) return `${+(n / 1e3).toFixed(1)}k`;
        return (Math.round(n * 100) / 100).toLocaleString();
    };
    const hours = (minutes) => (minutes >= 60 ? `${Math.floor(minutes / 60)}h ${minutes % 60}m` : `${minutes}m`);

    function render() {
        route = location.pathname.replace(/^\/+|\/+$/g, '').split('/').map(decodeURIComponent);
        const page = route[0] || 'home';
        for (const tab of document.querySelectorAll('#tabs a')) tab.classList.toggle('on', tab.dataset.page === page);
        const isExplorer = page === 'enchantments';
        explorer.hidden = !isExplorer;
        view.hidden = isExplorer;
        document.title = isExplorer ? 'Enchantments · beans' : page === 'home' ? 'beans' : `${titleCase(page === 'player' ? route[1] || '' : page)} · beans`;
        if (isExplorer) return;
        const html = page === 'player' ? pages.player(route[1] || '') : (pages[page] || pages.home)(route[1], route[2]);
        if (html != null) view.innerHTML = html;
    }

    async function refresh() {
        try {
            const response = await fetch('api/status', { cache: 'no-store' });
            if (!response.ok) return;
            status = await response.json();
            if (route[0] !== 'player' && route[0] !== 'enchantments') render();
        } catch {}
    }

    // countdowns tick without a refetch
    setInterval(() => {
        for (const el of document.querySelectorAll('[data-ends]')) el.textContent = left(+el.dataset.ends - Date.now() / 1000);
    }, 1000);
    setInterval(() => { if (!document.hidden) refresh(); }, 15000);

    document.addEventListener('click', (ev) => {
        const copy = ev.target.closest('[data-copy]');
        if (copy) {
            navigator.clipboard?.writeText(copy.dataset.copy);
            copy.classList.add('copied');
            setTimeout(() => copy.classList.remove('copied'), 1200);
        }
        const spoiler = ev.target.closest('.spoiler');
        if (spoiler) spoiler.classList.add('shown');
    });
    // name suggestions while typing
    const suggestions = document.createElement('datalist');
    suggestions.id = 'find-list';
    document.body.append(suggestions);
    $('#find-name').setAttribute('list', 'find-list');
    let searchTimer;
    $('#find-name').addEventListener('input', (ev) => {
        clearTimeout(searchTimer);
        const q = ev.target.value.trim();
        if (q.length < 2) return;
        searchTimer = setTimeout(async () => {
            try {
                const found = await (await fetch(`api/search?q=${encodeURIComponent(q)}`)).json();
                suggestions.innerHTML = found.map((p) => `<option value="${esc(p.name)}">`).join('');
            } catch {}
        }, 200);
    });
    $('#find').addEventListener('submit', (ev) => {
        ev.preventDefault();
        const name = $('#find-name').value.trim();
        if (name) go(`/player/${encodeURIComponent(name)}`);
    });
    // who's signed in, top right
    function renderMe() {
        const box = $('#me');
        if (!me || !me.enabled) { box.innerHTML = ''; return; }
        if (!me.name) { box.innerHTML = '<a class="button small discord" href="login">Sign in</a>'; return; }
        box.innerHTML = `<button class="me-button" id="me-button" aria-haspopup="true">
                ${avatar(me.uuid, 28)}<span>${esc(me.name)}</span><span class="caret">▾</span>
            </button>
            <div class="me-menu" id="me-menu" hidden>
                <div class="me-head muted small">Signed in as <b>${esc(me.discord.name)}</b></div>
                <a href="/player/${encodeURIComponent(me.name)}">Your profile</a>
                <a href="/account">Account</a>
                <form method="post" action="logout"><button>Sign out</button></form>
            </div>`;
    }
    async function loadMe() {
        try {
            me = await (await fetch('api/me', { cache: 'no-store' })).json();
        } catch {
            me = { enabled: false };
        }
        renderMe();
        if (['account', 'giveaways', 'changelog', ''].includes(route[0] || '')) render();
    }
    document.addEventListener('click', async (ev) => {
        const gw = ev.target.closest('[data-giveaway]');
        if (gw) {
            gw.disabled = true;
            const { giveaway: id, action } = gw.dataset;
            try {
                const response = await fetch(`api/giveaway?id=${encodeURIComponent(id)}&action=${action}`, { method: 'POST' });
                const result = response.ok ? await response.json() : { ok: false, message: 'Sign in again to do that.' };
                if (result.ok) {
                    me.giveaways = action === 'leave' ? me.giveaways.filter((g) => g !== id) : [...(me.giveaways || []), id];
                    const g = status?.giveaways.find((x) => String(x.id) === id);
                    if (g) g.entries += action === 'leave' ? -1 : 1;
                    render();
                } else {
                    gw.disabled = false;
                    const note = gw.closest('.gw-action')?.querySelector('.gw-message');
                    if (note) note.textContent = result.message;
                }
            } catch {
                gw.disabled = false;
            }
            return;
        }
        const menu = $('#me-menu');
        if (ev.target.closest('#me-button')) { menu.hidden = !menu.hidden; return; }
        if (menu && !ev.target.closest('#me-menu form')) menu.hidden = true;
        if (ev.target.closest('#unlink')) {
            if (!confirm(`Unlink ${me.name} from ${me.discord.name}? You'll be signed out and lose the linked role.`)) return;
            const response = await fetch('api/unlink', { method: 'POST' });
            if (response.ok) { me = { enabled: me.enabled }; renderMe(); go('/'); }
        }
    });

    function go(path) {
        if (path !== location.pathname) history.pushState(null, '', path);
        window.scrollTo(0, 0);
        render();
        window.dispatchEvent(new Event('route'));
    }
    // internal links swap the page without a reload
    document.addEventListener('click', (ev) => {
        const link = ev.target.closest('a[href^="/"]');
        if (!link || ev.ctrlKey || ev.metaKey || ev.shiftKey || ev.button !== 0) return;
        ev.preventDefault();
        go(link.getAttribute('href'));
    });
    window.addEventListener('popstate', render);
    // old #/ links still land in the right place
    if (location.hash.startsWith('#/')) history.replaceState(null, '', location.hash.slice(1));
    render();
    refresh();
    loadMe();
})();
