import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const publicDir = path.join(path.dirname(fileURLToPath(import.meta.url)), '..', 'public');
const read = (file) => fs.readFileSync(path.join(publicDir, file), 'utf8');

/**
 * El tema fosc no es trenca en silenci.
 *
 * Abans, els camps eren blancs amb el text clar del tema (no es veia què
 * s'escrivia), les capçaleres de taula es quedaven clares i els títols de les
 * vistes, clars sobre un fons clar. Les vistes fan servir classes de Tailwind
 * pensades per al tema clar, i css/dark.css les tradueix: aquests tests vigilen
 * que cap classe nova d'aquestes es quedi sense traduir.
 */

/** Les classes de color que el CSS compilat té, és a dir, les que fa servir l'aplicació. */
function usedClasses() {
    const tailwind = read('css/tailwind.css');
    return new Set([...tailwind.matchAll(/\.((?:hover\\:)?(?:bg|text)-[a-z]+(?:-\d+)?(?:\\\/\d+)?)(?=[\s{:,>.])/g)]
        .map(match => match[1]));
}

/** Les que en fosc no es llegirien: fons clars, grisos de text i colors amb significat en to fosc. */
const NEEDS_DARK = [
    /^bg-white$/,
    /^bg-(gray|slate)-(50|100|200|300)$/,
    /^hover\\:bg-(gray|slate|red)-(50|100)$/,
    /^bg-(amber|blue|emerald|green|indigo|red|teal|violet|orange|yellow)-(50|100)$/,
    /^text-(gray|slate)-(400|500|600|700|800|900)$/,
    /^text-(red|green|emerald|teal|orange|amber|blue|indigo|violet|yellow)-(500|600|700|800|900)$/,
    /^text-primary$/
];

test('cada classe clara que fa servir l\'aplicació té el seu equivalent fosc a dark.css', () => {
    const dark = read('css/dark.css');
    const missing = [...usedClasses()]
        .filter(name => NEEDS_DARK.some(pattern => pattern.test(name)))
        .filter(name => !dark.includes(`.${name}`));
    assert.deepEqual(missing, [],
        `sense equivalent fosc: ${missing.join(', ')}. Afegeix-lo a public/css/dark.css (o posa la variant dark: a la vista i aquí també).`);
});

test('dark.css es carrega després de tailwind.css, perquè a igual especificitat mani', () => {
    const html = read('index.html');
    const tailwind = html.indexOf('href="css/tailwind.css"');
    const dark = html.indexOf('href="css/dark.css"');
    assert.ok(tailwind > 0 && dark > tailwind, 'index.html ha de carregar css/dark.css després de css/tailwind.css');
});

test('els CSS van a les capes de Tailwind 4: els propis a components, dark.css a utilities', () => {
    // Fora de cap capa, un CSS guanya a totes: .material-symbols-outlined
    // trepitjaria un «hidden» de la vista, i dark.css una variant dark:.
    const html = read('index.html');
    const stylesheets = [...html.matchAll(/<link rel="stylesheet" href="([^"]+)">/g)].map(match => match[1]);
    assert.equal(stylesheets[0], 'css/layers.css', 'layers.css fixa l\'ordre de les capes: ha de ser el primer CSS');
    for (const file of ['css/main.css', 'css/layout.css', 'css/components.css', 'vendor/material-symbols/outlined.css']) {
        assert.ok(!stylesheets.includes(file), `${file} s'ha de carregar des de layers.css, dins d'una capa`);
    }

    const layers = read('css/layers.css').replace(/\/\*[\s\S]*?\*\//g, '');
    assert.match(layers, /^\s*@layer properties, theme, base, components, utilities;/);
    for (const file of ['../vendor/material-symbols/outlined.css', 'main.css', 'layout.css', 'components.css']) {
        assert.ok(layers.includes(`@import url("${file}") layer(components);`), `${file} no és a la capa de components`);
    }

    // dark.css: la vora per defecte a la capa base (sota qualsevol classe) i la
    // resta a la d'utilitats. Res fora de cap capa.
    const dark = read('css/dark.css').replace(/\/\*[\s\S]*?\*\//g, '').trim();
    assert.match(dark, /^@layer base \{[^{}]*\{[^{}]*\}\s*\}\s*@layer utilities \{[\s\S]*\}$/,
        'dark.css: la vora per defecte dins de @layer base i la resta dins de @layer utilities');
});

test('les traduccions de dark.css no passen per davant d\'una variant dark: escrita a la vista', () => {
    // :where(html.dark) no suma especificitat: una classe .dark\:x de la vista
    // n'ha de tenir més. Un "html.dark .bg-white" la trepitjaria.
    const dark = read('css/dark.css').replace(/\/\*[\s\S]*?\*\//g, '');
    const utilityRules = [...dark.matchAll(/^([^{}@]+)\{/gm)]
        .map(match => match[1].trim())
        .filter(selector => /\.(bg|text|border|divide|hover)/.test(selector));
    const unsafe = utilityRules.filter(selector => selector.split(',')
        .some(part => !part.trim().startsWith(':where(html.dark)')));
    assert.deepEqual(unsafe, []);
});

test('els camps i les taules agafen els colors del tema, no un blanc fix', () => {
    const components = read('css/components.css');
    const formControl = components.match(/\.form-control, \.input \{[^}]*\}/)[0];
    assert.match(formControl, /background-color: var\(--bg-input\)/);
    assert.match(formControl, /color: var\(--text-main\)/);
    assert.match(components.match(/\.table th \{[^}]*\}/)[0], /background-color: var\(--bg-subtle\)/);

    const main = read('css/main.css');
    const darkBlock = main.match(/html\.dark \{[^}]*\}/)[0];
    for (const variable of ['--bg-content', '--bg-input', '--bg-subtle', '--bg-muted']) {
        assert.ok(darkBlock.includes(variable), `falta ${variable} al tema fosc`);
    }
    assert.match(darkBlock, /color-scheme: dark/);
});

/** Les variables de color d'un tema: les de :root, i a sobre les de html.dark si és el fosc. */
function themeColors(dark) {
    const main = read('css/main.css');
    const blocks = [main.match(/:root \{([^}]*)\}/)[1], ...(dark ? [main.match(/html\.dark \{([^}]*)\}/)[1]] : [])];
    return new Map(blocks.flatMap(block => [...block.matchAll(/(--[\w-]+):\s*(#[0-9a-f]{6})\b/gi)].map(match => [match[1], match[2]])));
}

function contrast(first, second) {
    const luminance = (hex) => {
        const [red, green, blue] = [1, 3, 5].map(index => {
            const value = parseInt(hex.slice(index, index + 2), 16) / 255;
            return value <= 0.03928 ? value / 12.92 : ((value + 0.055) / 1.055) ** 2.4;
        });
        return 0.2126 * red + 0.7152 * green + 0.0722 * blue;
    };
    const [lighter, darker] = [luminance(first), luminance(second)].sort((left, right) => right - left);
    return (lighter + 0.05) / (darker + 0.05);
}

test('la navegació i els textos fixos es llegeixen en tots dos temes', () => {
    // La barra lateral segueix el tema: els seus colors són variables, i aquí
    // es mesuren les parelles que fan servir el menú, la capçalera i les vistes.
    const pairs = [
        ['--text-main', '--bg-sidebar'], ['--text-secondary', '--bg-sidebar'], ['--text-main', '--bg-hover'],
        ['--accent-text', '--accent-soft'], ['--accent-text', '--bg-surface'], ['--accent-text', '--bg-content'],
        ['--text-secondary', '--bg-surface'], ['--text-secondary', '--bg-content'], ['--text-secondary', '--bg-subtle']
    ];
    const weak = [];
    for (const dark of [false, true]) {
        const colors = themeColors(dark);
        for (const [text, background] of pairs) {
            assert.ok(colors.has(text) && colors.has(background), `falta ${text} o ${background}`);
            const ratio = contrast(colors.get(text), colors.get(background));
            if (ratio < 4.5) weak.push(`${text} sobre ${background} (${dark ? 'fosc' : 'clar'}): ${ratio.toFixed(2)}`);
        }
    }
    assert.deepEqual(weak, []);
});

test('la barra lateral fa servir les variables del tema, no colors fixos', () => {
    const html = read('index.html');
    const sidebar = html.slice(html.indexOf('<nav class="sidebar"'), html.indexOf('<main'));
    assert.ok(sidebar.length > 500, 'no s\'ha trobat la barra lateral');
    assert.deepEqual(sidebar.match(/\btext-(slate|gray)-\d+\b|\btext-primary\b|#[0-9a-f]{6}/g), null);

    const layout = read('css/layout.css');
    for (const rule of ['.sidebar-logo', '.sidebar .nav-link', '.sidebar .nav-link.active']) {
        const block = layout.match(new RegExp(`${rule.replace(/\./g, '\\.')} \\{[^}]*\\}`))[0];
        assert.match(block, /(?<![\w-])color: var\(--/, `${rule} ha d'agafar el color del tema`);
    }
});
