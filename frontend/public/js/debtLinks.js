import { t } from './i18n.js';

/**
 * Vincular un moviment a un deute, amb el mateix criteri a l'edició d'un
 * moviment (Transaccions) i a la revisió d'un extracte: el nom de cada deute al
 * desplegable i la categoria que es proposa.
 */

/**
 * La categoria que toca a un moviment d'un deute, segons el sentit.
 *
 * Un préstec compta al pressupost pels moviments: el que em deixen eixampla
 * el que es pot repartir, i el que torno n'és una despesa. Triar el deute
 * proposa la categoria perquè no s'hagi de recordar quina és; si el moviment
 * és una altra cosa (el sopar que un amic em va pagar), es pot canviar.
 */
const DEBT_CATEGORIES = {
    DEC: { INCOME: 'Préstecs rebuts', EXPENSE: 'Pagament de deutes' },
    EM_DEUEN: { EXPENSE: 'Préstecs fets', INCOME: 'Cobrament de préstecs' }
};

/** El nom de la categoria per a un moviment d'aquest tipus vinculat a aquest deute; null si no n'hi ha. */
export function suggestedDebtCategory(debt, type) {
    return DEBT_CATEGORIES[debt?.direccio]?.[type] || null;
}

/** «Pares (dec)», «Steam Deck (dec, saldat)»: el deute i en quin sentit va. */
export function debtOptionLabel(debt) {
    const key = debt.direccio === 'DEC'
        ? (debt.saldat ? 'transactions.debt-option-owe-settled' : 'transactions.debt-option-owe')
        : (debt.saldat ? 'transactions.debt-option-owed-settled' : 'transactions.debt-option-owed');
    return t(key, { name: debtDisplayName(debt) });
}

/** «Joan · Sopar»: el deute amb la persona davant, si en té. */
export function debtDisplayName(debt) {
    return debt?.persona?.nom ? `${debt.persona.nom} · ${debt.nom}` : (debt?.nom || '');
}

const pendingCents = (debt) => Math.round((Number.parseFloat(debt.pendent) || 0) * 100);

/**
 * Els deutes de cada persona junts, per a Deutes: un bloc per persona, per
 * ordre alfabètic, amb el que em deu i el que li dec. Els que no tenen
 * persona (la Steam Deck a terminis, les despeses compartides d'abans) van a
 * part, com sempre.
 *
 * Dins de cada bloc, els oberts primer: els saldats ja no demanen res.
 *
 * @returns {{ people: Array<{ person, debts, owedToMe, iOwe }>, withoutPerson: Array }}
 */
export function groupByPerson(debts) {
    const byPerson = new Map();
    const withoutPerson = [];
    for (const debt of debts || []) {
        if (!debt.persona?.id) {
            withoutPerson.push(debt);
            continue;
        }
        if (!byPerson.has(debt.persona.id)) {
            byPerson.set(debt.persona.id, { person: debt.persona, debts: [], owedCents: 0, oweCents: 0 });
        }
        const block = byPerson.get(debt.persona.id);
        block.debts.push(debt);
        if (debt.direccio === 'EM_DEUEN') block.owedCents += pendingCents(debt);
        else block.oweCents += pendingCents(debt);
    }
    const people = [...byPerson.values()]
        .map(({ person, debts: ofPerson, owedCents, oweCents }) => ({
            person,
            debts: [...ofPerson].sort((left, right) => Number(Boolean(left.saldat)) - Number(Boolean(right.saldat))),
            owedToMe: owedCents / 100,
            iOwe: oweCents / 100
        }))
        .sort((left, right) => left.person.nom.localeCompare(right.person.nom));
    return { people, withoutPerson };
}
