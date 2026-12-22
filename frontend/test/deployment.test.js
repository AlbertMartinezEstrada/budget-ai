import test from 'node:test';
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';

// api.js llegeix window en carregar-se.
global.window = { location: { protocol: 'http:', hostname: 'localhost', port: '3000' } };
const { backendUrl } = await import('../public/js/api.js');
const { contentSecurityPolicy, createApp } = await import('../index.js');

const caddyfile = await readFile(new URL('../Caddyfile', import.meta.url), 'utf8');
const compose = await readFile(new URL('../../docker-compose.prod.yml', import.meta.url), 'utf8');

/** El text d'un servei del compose: des del seu nom fins al següent. */
function serviceBlock(name) {
    const start = compose.indexOf(`\n  ${name}:\n`);
    assert.ok(start > 0, `docker-compose.prod.yml no té el servei ${name}`);
    const rest = compose.slice(start + 1);
    const end = rest.slice(1).search(/^( {2})?[a-z_]+:$/m);
    return end < 0 ? rest : rest.slice(0, end + 1);
}

test('a casa el backend és al port 8000; en producció, a /api del mateix domini', () => {
    assert.equal(backendUrl({ protocol: 'http:', hostname: 'localhost', port: '3000' }), 'http://localhost:8000');
    assert.equal(backendUrl({ protocol: 'http:', hostname: 'mi-pc', port: '3000' }), 'http://mi-pc:8000');
    assert.equal(backendUrl({ protocol: 'https:', hostname: 'finances.example', port: '' }), 'https://finances.example/api');
});

test('Caddy envia la mateixa política i les mateixes capçaleres que index.js', async () => {
    assert.ok(caddyfile.includes(`Content-Security-Policy "${contentSecurityPolicy('')}"`),
        'si canvies la política a index.js, canvia-la també al Caddyfile');

    const server = createApp().listen(0);
    try {
        const { headers } = await fetch(`http://127.0.0.1:${server.address().port}/`);
        for (const name of ['X-Content-Type-Options', 'X-Frame-Options', 'Referrer-Policy', 'Cache-Control']) {
            assert.match(caddyfile, new RegExp(`${name} ${headers.get(name)}\\n`), `${name} no és igual al Caddyfile`);
        }
    } finally {
        server.close();
    }
});

test('en producció el servidor MCP no surt a internet', () => {
    const blocked = caddyfile.indexOf('handle /api/mcp*');
    assert.ok(blocked > 0 && blocked < caddyfile.indexOf('handle_path /api/*'), 'falta tancar /api/mcp al Caddyfile');
});

test('en producció només Caddy té ports oberts', () => {
    assert.doesNotMatch(serviceBlock('db'), /^\s+ports:/m);
    assert.doesNotMatch(serviceBlock('backend'), /^\s+ports:/m);
    assert.match(serviceBlock('caddy'), /^\s+ports:/m);
});

test('en producció la cookie és sempre Secure i el backend es refia només de Caddy', () => {
    const backend = serviceBlock('backend');
    assert.match(backend, /- AUTH_SECURE_COOKIE=true$/m);
    // Sense això, tothom compta com una sola adreça i cinc errors bloquegen
    // tothom; i només val si al backend no s'hi arriba sense passar per Caddy.
    assert.match(backend, /- SERVER_FORWARD_HEADERS_STRATEGY=native$/m);
});
