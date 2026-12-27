import { getPossibleRepeats, deleteTransaction, formatCurrency, escapeHtml } from '../../api.js';
import { t, formatDate } from '../../i18n.js';
import { askUndoDebts } from './undoDebts.js';

/**
 * L'avís de moviments que podrien estar desats dues vegades, a Transaccions.
 *
 * El cas típic és un sopar apuntat a mà que després arriba amb l'extracte. El
 * backend només proposa: aquí es veuen els dos costat a costat i l'usuari
 * esborra el que sobra o diu que són diferents.
 *
 * Els que diu que són diferents es recorden en aquest navegador, com els
 * traspassos descartats: és una comoditat, no una dada.
 */

const DISMISSED_KEY = 'budget-ai.repetits-descartats';

function dismissedPairs() {
    try {
        return new Set(JSON.parse(localStorage.getItem(DISMISSED_KEY) || '[]'));
    } catch {
        return new Set();
    }
}

function dismiss(key) {
    try {
        localStorage.setItem(DISMISSED_KEY, JSON.stringify([...dismissedPairs().add(key)]));
    } catch {
        // Sense emmagatzematge, simplement tornarà a sortir.
    }
}

const pairKey = (pair) => pair.moviments.map(({ id }) => id).sort((left, right) => left - right).join('-');

/** «Apuntat a mà · dividit en parts»: el que ajuda a saber quin es queda. */
const originOf = (transaction) => [
    t(transaction.manual ? 'repeated.manual' : 'repeated.imported'),
    transaction.categoria,
    transaction.dividit ? t('repeated.split') : null,
    transaction.deute ? t('repeated.debt') : null
].filter(Boolean).join(' · ');

/**
 * @param container el bloc on va l'avís; s'amaga si no hi ha res a dir
 * @param onDeleted per tornar a carregar la llista després d'esborrar-ne un
 * @returns refresh(), per tornar a buscar-los
 */
export function setUpPossibleRepeats(container, { onDeleted }) {
    let pairs = [];
    let expanded = false;

    const transactionCard = (transaction) => `
        <div class="flex items-start justify-between gap-2 rounded-xl border border-slate-200 dark:border-slate-700 p-3">
            <div class="min-w-0 text-sm">
                <div class="font-medium break-words">${escapeHtml(transaction.descripcio)}</div>
                <div class="text-xs text-slate-500 dark:text-slate-400">
                    ${escapeHtml(formatDate(transaction.data))} · ${escapeHtml(originOf(transaction))}
                </div>
            </div>
            <button type="button" class="btn btn-sm btn-outline shrink-0" data-action="delete-repeat"
                    data-id="${transaction.id}">${t('repeated.delete')}</button>
        </div>`;

    const render = () => {
        const dismissed = dismissedPairs();
        const visible = pairs.filter(pair => !dismissed.has(pairKey(pair)));
        container.classList.toggle('hidden', visible.length === 0);
        if (visible.length === 0) {
            container.innerHTML = '';
            return;
        }

        container.innerHTML = `
            <div class="flex flex-wrap items-center justify-between gap-2">
                <div class="text-sm">
                    <strong>${escapeHtml(t('repeated.found', { count: visible.length }))}</strong>
                    ${t('repeated.explanation')}
                </div>
                <button type="button" class="btn btn-sm btn-outline" data-action="toggle-repeats">
                    ${t(expanded ? 'unmarked.hide' : 'unmarked.review')}
                </button>
            </div>
            ${expanded ? `
                <div class="mt-3 divide-y divide-slate-200 dark:divide-slate-700">
                    ${visible.map(pair => `
                        <div class="py-3">
                            <div class="flex flex-wrap items-center justify-between gap-2 mb-2">
                                <span class="text-sm font-medium">${escapeHtml(pair.compte)} · ${formatCurrency(pair.import)}</span>
                                <button type="button" class="btn btn-sm btn-outline" data-action="dismiss-repeat"
                                        data-key="${pairKey(pair)}">${t('repeated.keep-both')}</button>
                            </div>
                            <div class="grid grid-cols-1 md:grid-cols-2 gap-2">${pair.moviments.map(transactionCard).join('')}</div>
                        </div>`).join('')}
                </div>
                <p class="text-xs text-slate-500 dark:text-slate-400 mt-2">${t('repeated.what-happens')}</p>
                <p class="text-error text-sm hidden mt-2" data-role="error"></p>` : ''}
        `;
    };

    const refresh = async () => {
        try {
            pairs = await getPossibleRepeats();
        } catch (error) {
            // Sense l'avís, la llista funciona igual.
            console.error('Error buscant moviments repetits:', error);
            pairs = [];
        }
        render();
    };

    container.addEventListener('click', async (event) => {
        const button = event.target.closest('button[data-action]');
        if (!button) return;

        if (button.dataset.action === 'toggle-repeats') {
            expanded = !expanded;
            render();
        } else if (button.dataset.action === 'dismiss-repeat') {
            dismiss(button.dataset.key);
            render();
        } else if (button.dataset.action === 'delete-repeat') {
            if (!confirm(t('repeated.confirm-delete'))) return;
            container.querySelectorAll('button').forEach(other => { other.disabled = true; });
            try {
                const id = Number(button.dataset.id);
                await deleteTransaction(id, await askUndoDebts(id));
                await onDeleted();
            } catch (failure) {
                await refresh();
                const error = container.querySelector('[data-role="error"]');
                if (!error) return;
                error.textContent = failure.message || t('repeated.delete-failed');
                error.classList.remove('hidden');
            }
        }
    });

    return refresh;
}
