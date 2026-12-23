import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { isDark, THEME_STORAGE_KEY } from '../public/js/theme.js';
import { chartTheme, seriesColor } from '../public/js/generalAnalysis.js';

const publicDir = path.join(path.dirname(fileURLToPath(import.meta.url)), '..', 'public');
const read = (file) => fs.readFileSync(path.join(publicDir, file), 'utf8');

test('el tema del sistema segueix el sistema; clar i fosc, no', () => {
    assert.equal(isDark('system', true), true);
    assert.equal(isDark('system', false), false);
    assert.equal(isDark('light', true), false);
    assert.equal(isDark('dark', false), true);
});

test('el tema es posa abans de pintar: themeBoot.js va abans dels CSS i llegeix la mateixa clau', () => {
    // És un script a part perquè la política de seguretat no en deixa cap dins
    // de l'HTML, i no pot importar theme.js: la clau s'hi repeteix.
    const html = read('index.html');
    const boot = html.indexOf('<script src="js/themeBoot.js"></script>');
    assert.ok(boot > 0 && boot < html.indexOf('<link rel="stylesheet"'), 'ha d\'anar abans del primer CSS, sense defer');
    assert.ok(read('js/themeBoot.js').includes(`'${THEME_STORAGE_KEY}'`));
});

test('el color d\'una sèrie porta els dos temes', () => {
    assert.equal(seriesColor(1), `light-dark(${chartTheme(false).series[1]}, ${chartTheme(true).series[1]})`);
});

test('cada vista surt una vegada al menú, i la barra del mòbil només porta a vistes del menú', () => {
    const html = read('index.html');
    const viewsOf = (from, to) => [...html.slice(html.indexOf(from), html.indexOf(to, html.indexOf(from)))
        .matchAll(/href="#([a-z]+)" data-view="([a-z]+)"/g)].map(match => {
        assert.equal(match[1], match[2], 'l\'adreça de l\'enllaç ha de ser la de la vista');
        return match[1];
    });
    const menu = viewsOf('<nav class="sidebar"', '</nav>');
    const views = read('js/app.js').match(/const VIEWS = \[([^\]]*)\]/)[1].match(/[a-z]+/g);
    assert.deepEqual([...menu].sort(), [...views].sort());
    const bottom = viewsOf('<nav class="bottom-nav"', '</nav>');
    assert.equal(bottom.length, 4);
    assert.deepEqual(bottom.filter(view => !menu.includes(view)), []);
});
