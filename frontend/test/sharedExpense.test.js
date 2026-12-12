import test from 'node:test';
import assert from 'node:assert/strict';
import {
    equalShare, canShare, canRepay, repaymentCandidates, openSharedExpenseDebts, splitBalance, likelyDebtor
} from '../public/js/sharedExpense.js';

test('a parts iguals, el cèntim que no es reparteix és meu', () => {
    assert.deepEqual(equalShare(40, 4), { mine: 10, each: 10, owed: 30 });
    // 40 entre 3: em deuen 13,33 cadascú, i la meva part s'emporta el cèntim.
    assert.deepEqual(equalShare('40.00', 3), { mine: 13.34, each: 13.33, owed: 26.66 });
    // Menys de dues persones no és compartir: es compta com a dues.
    assert.deepEqual(equalShare(40, 1), { mine: 20, each: 20, owed: 20 });
});

test('només es comparteix una despesa lliure, i només la torna un ingrés lliure', () => {
    const dinner = { type: 'EXPENSE', cost: 40 };
    const bizum = { type: 'INCOME', cost: 10 };
    assert.equal(canShare(dinner), true);
    assert.equal(canShare(bizum), false);
    assert.equal(canShare({ ...dinner, parts: [{}, {}] }), false);
    assert.equal(canShare({ ...dinner, deute_id: 3 }), false);
    assert.equal(canShare({ ...dinner, compte_contrapart_id: 2 }), false);
    // -1 vol dir «sense deute» o «ja no és un traspàs».
    assert.equal(canShare({ ...dinner, deute_id: -1, compte_contrapart_id: -1 }), true);

    assert.equal(canRepay(bizum), true);
    assert.equal(canRepay(dinner), false);
    assert.equal(canRepay({ ...bizum, deute_id: 3 }), false);
    assert.equal(canRepay({ ...bizum, compte_contrapart_id: 2 }), false);
});

test('els candidats: ingressos lliures dins la finestra, primer els de la part de cadascú', () => {
    const payment = { type: 'EXPENSE', cost: 40, data: '2026-10-03' };
    const movements = [
        payment,
        { id: 1, type: 'INCOME', cost: 7, data: '2026-10-04' },
        { id: 2, type: 'INCOME', cost: 10, data: '2026-10-06' },
        { id: 3, type: 'INCOME', cost: 10, data: '2026-10-05' },
        { id: 4, type: 'INCOME', cost: 10, data: '2027-01-30' },
        { id: 5, type: 'INCOME', cost: 10, data: '2026-10-04', deute_id: 8 },
        { id: 6, type: 'EXPENSE', cost: 10, data: '2026-10-04' }
    ];

    const saved = repaymentCandidates(payment, movements, { each: 10, window: { before: 7, after: 90 } });
    assert.deepEqual(saved.map(movement => movement.id), [3, 2, 1]);

    // Sense finestra (la revisió d'un extracte), també el del gener.
    const all = repaymentCandidates(payment, movements, { each: 10 });
    assert.deepEqual(all.map(movement => movement.id), [3, 2, 4, 1]);
});

test('el Bizum que arriba tard només va a un deute que em deuen, no saldat i on l\'avançament no compta', () => {
    const sharedDinner = [
        { type: 'EXPENSE', es_part: true, exclos_pressupost: true },
        { type: 'INCOME', exclos_pressupost: true }
    ];
    const debts = [
        { id: 1, direccio: 'EM_DEUEN', pendent: 10, moviments: sharedDinner },
        { id: 2, direccio: 'EM_DEUEN', pendent: 0, moviments: sharedDinner },
        { id: 3, direccio: 'DEC', pendent: 500, moviments: [] },
        // Un préstec a un amic que compta com a despesa: el que em torni ha de
        // comptar com a ingrés, i aquest Bizum s'excloria.
        { id: 4, direccio: 'EM_DEUEN', pendent: 200, moviments: [{ type: 'EXPENSE', exclos_pressupost: false }] },
        // Un deute sense cap avançament vinculat: no n'ha comptat cap.
        { id: 5, direccio: 'EM_DEUEN', pendent: 50 }
    ];
    assert.deepEqual(openSharedExpenseDebts(debts).map(debt => debt.id), [1, 5]);
});

test('repartit a mà: la meva part és el que queda i cada Bizum compta a la persona triada', () => {
    const debtors = [{ nom: 'Joan', import: '15' }, { nom: 'Marta', import: 10 }];
    const balance = splitBalance(50, debtors, [{ debtor: 1, cost: 10 }]);
    assert.equal(balance.mine, 25);
    assert.equal(balance.owed, 25);
    assert.equal(balance.repaid, 10);
    assert.deepEqual(balance.rows.map(row => row.pending), [15, 0]);
    assert.equal(balance.problem, null);
    // Tot per als altres també val: la meva part és zero.
    assert.equal(splitBalance(25, debtors).problem, null);
});

test('repartit a mà: el que no quadra es diu abans de desar, com ho diria el backend', () => {
    assert.equal(splitBalance(50, []).problem, 'no-debtors');
    assert.equal(splitBalance(50, [{ nom: ' ', import: 10 }]).problem, 'name-missing');
    // «joan» i «Joan» són la mateixa persona.
    assert.equal(splitBalance(50, [{ nom: 'Joan', import: 10 }, { nom: ' joan', import: 5 }]).problem, 'name-twice');
    assert.equal(splitBalance(50, [{ nom: 'Joan', import: 0 }]).problem, 'amount-invalid');
    assert.equal(splitBalance(50, [{ nom: 'Joan', import: '12.345' }]).problem, 'amount-invalid');
    assert.equal(splitBalance(20, [{ nom: 'Joan', import: 15 }, { nom: 'Marta', import: 10 }]).problem, 'over-total');
    const tooMuch = splitBalance(50, [{ nom: 'Joan', import: 5 }], [{ debtor: 0, cost: 10 }]);
    assert.equal(tooMuch.problem, 'repaid-too-much');
    assert.equal(tooMuch.rows[0].tooMuch, true);
});

test('un Bizum marcat va a qui li toca aquest import i encara no en té cap', () => {
    const debtors = [{ nom: 'Joan', import: 15 }, { nom: 'Marta', import: 10 }, { nom: 'Pau', import: 10 }];
    assert.equal(likelyDebtor(10, debtors), 1);
    assert.equal(likelyDebtor('10.00', debtors, new Set([1])), 2);
    assert.equal(likelyDebtor(7, debtors), 0);
});
