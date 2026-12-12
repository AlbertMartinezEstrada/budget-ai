import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';

let module;

test.before(async () => {
    module = await import('../public/js/debtLinks.js');
    // Els textos es comproven en català, l'idioma de referència.
    const i18n = await import('../public/js/i18n.js');
    const catalan = fs.readFileSync(new URL('../public/lang/Language_ca.properties', import.meta.url), 'utf8');
    i18n.setMessages('ca', i18n.parseProperties(catalan));
});

test('la categoria proposada depèn del sentit del deute i del moviment', () => {
    const owe = { direccio: 'DEC' };
    const owed = { direccio: 'EM_DEUEN' };
    // La quota de la Steam Deck és una devolució; l'entrada del préstec, un ingrés.
    assert.equal(module.suggestedDebtCategory(owe, 'EXPENSE'), 'Pagament de deutes');
    assert.equal(module.suggestedDebtCategory(owe, 'INCOME'), 'Préstecs rebuts');
    assert.equal(module.suggestedDebtCategory(owed, 'EXPENSE'), 'Préstecs fets');
    assert.equal(module.suggestedDebtCategory(owed, 'INCOME'), 'Cobrament de préstecs');
    // Sense deute, o un sentit que no es coneix, no es proposa res.
    assert.equal(module.suggestedDebtCategory(undefined, 'EXPENSE'), null);
    assert.equal(module.suggestedDebtCategory({ direccio: 'ALTRE' }, 'EXPENSE'), null);
});

test('cada deute diu en quin sentit va, i si ja està saldat', () => {
    assert.equal(module.debtOptionLabel({ nom: 'Steam Deck', direccio: 'DEC' }), 'Steam Deck (dec)');
    assert.match(module.debtOptionLabel({ nom: 'Steam Deck', direccio: 'DEC', saldat: true }), /^Steam Deck \(dec, saldat/);
    assert.match(module.debtOptionLabel({ nom: 'Sopar', direccio: 'EM_DEUEN' }), /^Sopar \(/);
    assert.notEqual(module.debtOptionLabel({ nom: 'Sopar', direccio: 'EM_DEUEN' }),
        module.debtOptionLabel({ nom: 'Sopar', direccio: 'DEC' }));
});

test('els deutes d\'una persona van junts, amb el que em deu i el que li dec', () => {
    const joan = { id: 1, nom: 'Joan' };
    const anna = { id: 2, nom: 'Anna' };
    const debts = [
        { id: 10, nom: 'Sopar', direccio: 'EM_DEUEN', pendent: '15.00', persona: joan },
        { id: 11, nom: 'Aigua de casa', direccio: 'EM_DEUEN', pendent: 0, saldat: true, persona: joan },
        { id: 12, nom: 'Pica-pica', direccio: 'EM_DEUEN', pendent: '25.10', persona: joan },
        { id: 13, nom: 'Concert', direccio: 'DEC', pendent: 30, persona: joan },
        { id: 14, nom: 'Regal', direccio: 'EM_DEUEN', pendent: 5, persona: anna },
        { id: 15, nom: 'Steam Deck', direccio: 'DEC', pendent: 400 }
    ];
    const { people, withoutPerson } = module.groupByPerson(debts);

    assert.deepEqual(people.map(block => block.person.nom), ['Anna', 'Joan']);
    const joanBlock = people[1];
    assert.equal(joanBlock.owedToMe, 40.1);
    assert.equal(joanBlock.iOwe, 30);
    // El saldat, al final.
    assert.equal(joanBlock.debts.at(-1).id, 11);
    assert.deepEqual(withoutPerson.map(debt => debt.id), [15]);
});

test('el nom d\'un deute porta la persona davant, també al desplegable', () => {
    const debt = { nom: 'Sopar', direccio: 'EM_DEUEN', persona: { id: 1, nom: 'Joan' } };
    assert.equal(module.debtDisplayName(debt), 'Joan · Sopar');
    assert.equal(module.debtDisplayName({ nom: 'Steam Deck' }), 'Steam Deck');
    assert.match(module.debtOptionLabel(debt), /^Joan · Sopar \(/);
});
