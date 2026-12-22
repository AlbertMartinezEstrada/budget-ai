import { searchTransactions, escapeHtml, formatCurrency } from '../../api.js';
import { t, formatDate } from '../../i18n.js';
import { latestRequest } from '../../latestRequest.js';

/** El mateix límit que el backend (TransactionSearchService.MAX_TEXT_LENGTH). */
const MAX_TEXT_LENGTH = 200;

/** Buscar moviments pel que volen dir, i no per les paraules exactes. */
export function setUpSemanticSearch(section) {
    section.innerHTML = `
        <form class="flex flex-wrap items-end gap-2">
            <div class="flex-1" style="min-width: 14rem;">
                <label class="block text-sm font-medium mb-1" for="semantic-search-text">${t('search.label')}</label>
                <input type="search" id="semantic-search-text" class="form-control" required
                       maxlength="${MAX_TEXT_LENGTH}" autocomplete="off" enterkeyhint="search"
                       placeholder="${t('search.placeholder')}">
            </div>
            <button type="submit" class="btn btn-primary">${t('search.button')}</button>
        </form>
        <div id="semantic-search-results" role="status"></div>
    `;
    const input = section.querySelector('input');
    const results = section.querySelector('#semantic-search-results');
    const startRequest = latestRequest();

    section.querySelector('form').addEventListener('submit', async (event) => {
        event.preventDefault();
        const text = input.value.trim();
        if (!text) return;
        const isLatest = startRequest();
        try {
            const found = await searchTransactions(text);
            if (isLatest()) results.innerHTML = resultsMarkup(found);
        } catch (error) {
            if (isLatest()) {
                results.innerHTML = `<p class="mt-4 text-red-600 dark:text-red-400">${escapeHtml(error.message)}</p>`;
            }
        }
    });
    // Buidar el camp (la creu, o esborrant-lo) treu els resultats.
    input.addEventListener('input', () => {
        if (input.value) return;
        startRequest();
        results.innerHTML = '';
    });
}

function resultsMarkup(found) {
    if (!found.length) return `<p class="mt-4 text-slate-500 dark:text-slate-400">${t('search.nothing')}</p>`;
    return `<ul class="mt-4 space-y-2">${found.map(({ moviment: transaction }) => {
        const income = transaction.type === 'INCOME';
        const details = [formatDate(transaction.data), transaction.categoria, transaction.descripcio_curta]
            .filter(Boolean).map(escapeHtml).join(' · ');
        return `
            <li class="flex items-center justify-between gap-4">
                <span style="min-width: 0; overflow-wrap: anywhere;">
                    <span class="font-medium">${escapeHtml(transaction.empresa || t('common.unknown'))}</span>
                    <span class="block text-sm text-slate-500 dark:text-slate-400">${details}</span>
                </span>
                <span class="font-medium whitespace-nowrap ${income ? 'text-success' : 'text-error'}">${income ? '+' : '−'}${formatCurrency(transaction.cost)}</span>
            </li>`;
    }).join('')}</ul>`;
}
