import { getOpenedDebts, formatCurrency } from '../../api.js';
import { t } from '../../i18n.js';

/**
 * Si el moviment és un pagament compartit, pregunta què es fa amb els deutes
 * que va obrir.
 *
 * Abans es quedaven sempre: en esborrar un sopar apuntat per error, els amics
 * el continuaven devent i els seus Bizums no tornaven a comptar.
 *
 * @returns true si s'han de treure també
 */
export async function askUndoDebts(transactionId) {
    const debts = await getOpenedDebts(transactionId);
    if (debts.length === 0) return false;
    const people = debts.map(debt => `${debt.nom} (${formatCurrency(debt.import)})`).join(', ');
    return confirm(t('shared.undo-debts', { count: debts.length, people }));
}
