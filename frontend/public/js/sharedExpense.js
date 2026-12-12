/**
 * Despesa compartida: el sopar de 40 € entre quatre que pago jo, i els Bizums
 * que me'n tornen la part.
 *
 * Agrupats, compta la meva part (10 €), la resta queda com un deute que em
 * deuen (30 €) i els Bizums el van saldant sense comptar com a ingressos. El
 * backend ho aplica (SharedExpenseService); aquí hi ha els càlculs de la
 * pantalla, sense DOM, perquè es puguin provar sols.
 */

/** Els imports es comparen en cèntims: amb decimals, 0.1 + 0.2 no fa 0.3. */
const toCents = (value) => Math.round((Number.parseFloat(value) || 0) * 100);

const DAY = 24 * 60 * 60 * 1000;

/**
 * La meva part si es reparteix a parts iguals entre `people` persones, jo
 * inclòs. El cèntim que no es pot repartir és meu: que em deguin un cèntim de
 * menys, no de més. 40 € entre 3 → em deuen 13,33 cadascú i la meva part és 13,34.
 *
 * @returns {{ mine: number, each: number, owed: number }} en euros
 */
export function equalShare(total, people) {
    const totalCents = toCents(total);
    const count = Math.max(2, Math.floor(Number(people) || 0));
    const each = Math.floor(totalCents / count);
    const mine = totalCents - each * (count - 1);
    return { mine: mine / 100, each: each / 100, owed: (totalCents - mine) / 100 };
}

const hasParts = (movement) => (movement.parts || []).length > 0;
const hasDebt = (movement) => Number(movement.deute_id) > 0;
const isTransfer = (movement) => Number(movement.compte_contrapart_id) > 0;

/** Si es pot compartir: una despesa sense dividir, sense deute i que no és cap traspàs. */
export function canShare(movement) {
    return movement.type !== 'INCOME' && !hasParts(movement) && !hasDebt(movement) && !isTransfer(movement);
}

/** Si pot tornar una despesa compartida: un ingrés sense dividir, sense deute i que no és cap traspàs. */
export function canRepay(movement) {
    return movement.type === 'INCOME' && !hasParts(movement) && !hasDebt(movement) && !isTransfer(movement);
}

/**
 * Els ingressos que poden tornar un pagament, els d'import igual a la part de
 * cadascú primer (els Bizums d'un sopar a parts iguals), i després per data.
 *
 * @param window per als moviments ja desats, de quants dies abans a quants
 *               després del pagament: un Bizum d'un any després no és d'aquest
 *               sopar. Sense, tots (a la revisió d'un extracte, que ja és d'un mes).
 */
export function repaymentCandidates(payment, movements, { each = null, window = null } = {}) {
    const paidOn = Date.parse(payment.data);
    const eachCents = each === null ? null : toCents(each);
    return movements
        .filter(movement => movement !== payment && canRepay(movement))
        .filter(movement => {
            if (!window || Number.isNaN(paidOn)) return true;
            const days = (Date.parse(movement.data) - paidOn) / DAY;
            return days >= -window.before && days <= window.after;
        })
        .sort((left, right) => {
            const leftMatches = eachCents !== null && toCents(left.cost) === eachCents;
            const rightMatches = eachCents !== null && toCents(right.cost) === eachCents;
            if (leftMatches !== rightMatches) return leftMatches ? -1 : 1;
            return String(left.data).localeCompare(String(right.data));
        });
}

/**
 * On pot anar el Bizum que arriba tard: els deutes que em deuen, amb alguna
 * cosa pendent, i on el que vaig avançar no compta, com en una despesa
 * compartida. D'un préstec on l'avançament compta, el cobrament també ha de
 * comptar (AGENTS.md, 11: o compten tots dos o cap), i aquest Bizum es marca
 * com a exclòs: aquell es vincula des de l'edició del moviment.
 */
export function openSharedExpenseDebts(debts) {
    const advanceCounts = (debt) => (debt.moviments || [])
        .some(movement => movement.type === 'EXPENSE' && !movement.exclos_pressupost);
    return debts.filter(debt => debt.direccio === 'EM_DEUEN' && toCents(debt.pendent) > 0 && !advanceCounts(debt));
}

const sameName = (left, right) => String(left || '').trim().toLocaleLowerCase() === String(right || '').trim().toLocaleLowerCase();

/**
 * El repartiment a mà d'una despesa compartida: el que em deu cada persona,
 * els Bizums que ja me n'han tornat la part, i la meva part, que és el que
 * queda. Diu si es pot desar i, si no, per què, amb el mateix criteri que el
 * backend (SharedExpenseService).
 *
 * @param debtors    [{ nom, import }] en l'ordre de la pantalla
 * @param repayments [{ debtor, cost }]: cada Bizum triat i de quina fila és
 * @returns {{ mine, owed, repaid, rows: Array, problem: string|null }}
 *   rows    per persona: { amount, repaid, pending, tooMuch }
 *   problem la primera cosa que no quadra (null si es pot desar): 'no-debtors',
 *           'name-missing', 'name-twice', 'amount-invalid', 'over-total' o 'repaid-too-much'
 */
export function splitBalance(total, debtors = [], repayments = []) {
    const totalCents = toCents(total);
    const rows = debtors.map((debtor, index) => {
        const amountCents = toCents(debtor.import);
        const repaidCents = repayments
            .filter(repayment => Number(repayment.debtor) === index)
            .reduce((sum, repayment) => sum + toCents(repayment.cost), 0);
        return {
            amount: amountCents / 100,
            repaid: repaidCents / 100,
            pending: (amountCents - repaidCents) / 100,
            tooMuch: repaidCents > amountCents
        };
    });
    const owedCents = rows.reduce((sum, row) => sum + Math.round(row.amount * 100), 0);
    const mineCents = totalCents - owedCents;

    // Més que zero i amb cèntims com a molt: 12,345 € no es pot repartir.
    const amountInvalid = (raw) => {
        const value = Number.parseFloat(raw);
        return !(value > 0) || Math.abs(value * 100 - Math.round(value * 100)) > 1e-6;
    };
    let problem = null;
    if (debtors.length === 0) problem = 'no-debtors';
    else if (debtors.some(debtor => !String(debtor.nom || '').trim())) problem = 'name-missing';
    else if (debtors.some((debtor, index) => debtors.findIndex(other => sameName(other.nom, debtor.nom)) !== index)) problem = 'name-twice';
    else if (debtors.some(debtor => amountInvalid(debtor.import))) problem = 'amount-invalid';
    else if (mineCents < 0) problem = 'over-total';
    else if (rows.some(row => row.tooMuch)) problem = 'repaid-too-much';

    return {
        mine: mineCents / 100,
        owed: owedCents / 100,
        repaid: rows.reduce((sum, row) => sum + Math.round(row.repaid * 100), 0) / 100,
        rows,
        problem
    };
}

/**
 * A quina persona va un Bizum que es marca: la primera a qui li toca
 * exactament aquest import i encara no en té cap, o si no, la primera.
 *
 * @param taken les files que ja tenen algun Bizum
 */
export function likelyDebtor(cost, debtors, taken = new Set()) {
    const cents = toCents(cost);
    const exact = debtors.findIndex((debtor, index) => !taken.has(index) && toCents(debtor.import) === cents);
    return exact >= 0 ? exact : 0;
}
