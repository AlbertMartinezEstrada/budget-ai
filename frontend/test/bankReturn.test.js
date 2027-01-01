import { test } from 'node:test';
import assert from 'node:assert/strict';
import { parseBankReturn, bankWarnings } from '../public/js/bankReturn.js';

test('L\'adreça que torna el banc porta el codi i l\'estat, encara que la pàgina no s\'obri', () => {
    assert.deepEqual(parseBankReturn('  https://localhost:3000/?state=abc-1&code=x%2By  '), { code: 'x+y', state: 'abc-1' });
    assert.deepEqual(parseBankReturn('?code=c&state=s#upload'), { code: 'c', state: 's' });
});

test('Si s\'ha cancel·lat al banc, es diu el motiu', () => {
    assert.deepEqual(parseBankReturn('https://localhost:3000/?error=access_denied&state=abc'), { error: 'access_denied' });
});

test('Una adreça qualsevol no és cap tornada del banc', () => {
    for (const address of ['', null, undefined, 'https://localhost:3000/', 'https://banc.example/?code=1', 'hola']) {
        assert.equal(parseBankReturn(address), null);
    }
});

test('L\'avís del tauler suma el que hi ha per revisar i diu quins permisos han caducat', () => {
    const connections = [
        { banc: 'Banc A', caducada: true, comptes: [{ account_id: 1, per_revisar: 2 }, { account_id: 2, per_revisar: 1 }] },
        // Sense compte assignat no es pot revisar.
        { banc: 'Banc B', caducada: false, comptes: [{ account_id: null, per_revisar: 4 }] }
    ];
    assert.deepEqual(bankWarnings(connections), { pending: 3, expired: ['Banc A'] });
    assert.deepEqual(bankWarnings([]), { pending: 0, expired: [] });
});
