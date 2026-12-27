import { test } from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { readdirSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { dateInputValue } from '../public/js/dates.js';

test('el dia, amb zeros al davant', () => {
    assert.equal(dateInputValue(new Date(2026, 0, 5)), '2026-01-05');
});

test('a la matinada, el dia és el d\'aquí i no el d\'UTC', () => {
    // La zona horària es fixa en arrencar, així que cal un altre procés.
    const script = `import { dateInputValue } from ${JSON.stringify(new URL('../public/js/dates.js', import.meta.url).href)};
        process.stdout.write(dateInputValue(new Date('2026-12-22T23:30:00Z')));`;
    const output = execFileSync(process.execPath, ['--input-type=module', '-e', script],
        { env: { ...process.env, TZ: 'Europe/Madrid' }, encoding: 'utf8' });
    assert.equal(output, '2026-12-23');
});

test('cap vista treu el dia de toISOString()', () => {
    const root = new URL('../public/js/', import.meta.url).pathname;
    const files = readdirSync(root, { recursive: true }).filter(file => file.endsWith('.js'));
    const guilty = files.filter(file => /toISOString\(\)\s*\.(split|slice|substring)/.test(readFileSync(join(root, file), 'utf8')));
    assert.deepEqual(guilty, []);
});
