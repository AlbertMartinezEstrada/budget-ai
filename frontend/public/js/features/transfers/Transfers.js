import {
    getTransfers, deleteTransfer, getTransactions, createTransaction, deleteTransaction,
    getAccounts, getCategories, formatCurrency, escapeHtml
} from '../../api.js';
import { categoryOptions } from '../../categoryOptions.js';
import { allTransfers, transferCounts } from '../../transfers.js';
import { t, formatDate } from '../../i18n.js';
import { submitOnce } from '../../submitOnce.js';
import { dateInputValue } from '../../dates.js';

export async function initTransfers(container) {
    container.innerHTML = `
        <div class="page-header">
            <p class="page-subtitle">${t('transfers.subtitle')}</p>
            <button id="add-transfer-btn" class="btn btn-primary">
                <span class="material-symbols-outlined">add</span>
                ${t('transfers.add')}
            </button>
        </div>
        <div id="transfers-list" class="space-y-4"></div>

        <!-- Modal -->
        <div id="transfer-modal" class="fixed inset-0 bg-black/50 hidden items-center justify-center z-50 p-4">
            <div class="bg-white dark:bg-slate-800 rounded-2xl p-6 w-full max-w-md max-h-full overflow-y-auto">
                <h3 class="text-xl font-bold mb-4">${t('transfers.add')}</h3>
                <form id="transfer-form" class="space-y-4">
                    <div>
                        <label class="block text-sm font-medium mb-1" for="transfer-source">${t('transfers.source')}</label>
                        <select id="transfer-source" required class="form-control"></select>
                    </div>
                    <div>
                        <label class="block text-sm font-medium mb-1" for="transfer-destination">${t('transfers.destination')}</label>
                        <select id="transfer-destination" required class="form-control"></select>
                    </div>
                    <div id="transfer-category-wrapper" class="hidden">
                        <label class="block text-sm font-medium mb-1" for="transfer-category">${t('common.category')}</label>
                        <select id="transfer-category" class="form-control"></select>
                        <p class="text-xs text-gray-500 dark:text-slate-400 mt-1">${t('transfers.savings-category-hint')}</p>
                    </div>
                    <div>
                        <label class="block text-sm font-medium mb-1" for="transfer-amount">${t('common.amount')}</label>
                        <input type="number" id="transfer-amount" step="0.01" min="0.01" required class="form-control">
                    </div>
                    <div>
                        <label class="block text-sm font-medium mb-1" for="transfer-date">${t('common.date')}</label>
                        <input type="date" id="transfer-date" required class="form-control">
                    </div>
                    <div>
                        <label class="block text-sm font-medium mb-1" for="transfer-description">${t('common.description')}</label>
                        <input type="text" id="transfer-description" class="form-control">
                    </div>
                    <div class="flex gap-2 justify-end">
                        <button type="button" id="cancel-btn" class="btn btn-outline">${t('common.cancel')}</button>
                        <button type="submit" class="btn btn-primary">${t('common.save')}</button>
                    </div>
                </form>
            </div>
        </div>
    `;

    await loadAccountsSelect();
    await loadSavingsCategories();
    await loadTransfers();

    document.getElementById('transfer-date').value = dateInputValue();

    document.getElementById('add-transfer-btn').addEventListener('click', () => openModal());
    document.getElementById('cancel-btn').addEventListener('click', () => closeModal());
    document.getElementById('transfer-form').addEventListener('submit', submitOnce(handleSubmit));
    document.getElementById('transfers-list').addEventListener('click', handleListClick);
    document.getElementById('transfer-source').addEventListener('change', refreshCategoryField);
    document.getElementById('transfer-destination').addEventListener('change', refreshCategoryField);
}

let accounts = [];

async function loadAccountsSelect() {
    try {
        accounts = await getAccounts();
        const sourceSelect = document.getElementById('transfer-source');
        const destinationSelect = document.getElementById('transfer-destination');
        const options = accounts.map(account => `<option value="${account.id}">${escapeHtml(account.nom)} (${formatCurrency(account.saldo_actual)})</option>`).join('');
        sourceSelect.innerHTML = options;
        destinationSelect.innerHTML = options;
        refreshCategoryField();
    } catch (error) {
        console.error('Error loading accounts:', error);
    }
}

const accountById = (id) => accounts.find(account => account.id === id);

async function loadSavingsCategories() {
    try {
        document.getElementById('transfer-category').innerHTML =
            categoryOptions(await getCategories(), { sections: ['SAVINGS'], value: category => category.nom });
    } catch (error) {
        console.error('Error loading categories:', error);
    }
}

/** La categoria només surt si els diners s'aparten o tornen: entre comptes del dia a dia no compta. */
function refreshCategoryField() {
    const wrapper = document.getElementById('transfer-category-wrapper');
    wrapper.classList.toggle('hidden', !movesSavings());
}

function movesSavings() {
    const source = accountById(Number.parseInt(document.getElementById('transfer-source').value, 10));
    const destination = accountById(Number.parseInt(document.getElementById('transfer-destination').value, 10));
    return Boolean(source && destination) && transferCounts(source, destination);
}

async function loadTransfers() {
    try {
        const [oldTransfers, transactions] = await Promise.all([getTransfers(), getTransactions()]);
        renderTransfers(allTransfers(oldTransfers, transactions, accounts));
    } catch (error) {
        console.error('Error loading transfers:', error);
        document.getElementById('transfers-list').innerHTML = `<p class="text-red-600">${t('transfers.load-failed')}</p>`;
    }
}

function renderTransfers(transfers) {
    const container = document.getElementById('transfers-list');
    if (!transfers || transfers.length === 0) {
        container.innerHTML = `<p class="empty-state">${t('transfers.empty')}</p>`;
        return;
    }

    container.innerHTML = transfers.map(transfer => `
        <div class="bg-white dark:bg-slate-800 rounded-2xl p-4 shadow-xs border border-slate-200 dark:border-slate-700 flex items-center justify-between gap-3">
            <div class="flex items-center gap-4">
                <div class="w-10 h-10 shrink-0 rounded-full bg-blue-100 flex items-center justify-center">
                    <span class="material-symbols-outlined text-blue-600">swap_horiz</span>
                </div>
                <div>
                    <div class="font-medium wrap-anywhere">${escapeHtml(transfer.source || t('transfers.source-fallback'))} → ${escapeHtml(transfer.destination || t('transfers.destination-fallback'))}</div>
                    <div class="text-sm text-gray-500 dark:text-slate-400 wrap-anywhere">${formatDate(transfer.date)}${transfer.savingsCategory ? ` · ${escapeHtml(transfer.savingsCategory)}` : ''}${transfer.description ? ` · ${escapeHtml(transfer.description)}` : ''}</div>
                </div>
            </div>
            <div class="flex items-center gap-3 shrink-0">
                <span class="text-lg font-bold text-slate-800 dark:text-slate-100">${formatCurrency(transfer.amount)}</span>
                <button data-action="delete" data-kind="${transfer.kind}" data-id="${transfer.id}" class="icon-btn icon-btn-danger" title="${t('common.delete')}">
                    <span class="material-symbols-outlined">delete</span>
                </button>
            </div>
        </div>
    `).join('');
}

function openModal() {
    const modal = document.getElementById('transfer-modal');
    modal.classList.remove('hidden');
    modal.classList.add('flex');
}

function closeModal() {
    const modal = document.getElementById('transfer-modal');
    modal.classList.add('hidden');
    modal.classList.remove('flex');
    document.getElementById('transfer-form').reset();
    document.getElementById('transfer-date').value = dateInputValue();
    refreshCategoryField();
}

async function handleListClick(event) {
    const button = event.target.closest('button[data-action="delete"]');
    if (!button) return;

    const id = Number.parseInt(button.dataset.id, 10);
    if (!Number.isInteger(id)) return;
    if (!confirm(t('transfers.delete-confirm'))) return;

    try {
        await (button.dataset.kind === 'movement' ? deleteTransaction(id) : deleteTransfer(id));
        await loadTransfers();
        await loadAccountsSelect();
    } catch (error) {
        alert(error.message || t('transfers.delete-failed'));
    }
}

/**
 * Es desa com un moviment marcat com a traspàs, igual que des de Moviments.
 *
 * Abans tenia una taula a part (transfers), i el mateix gest donava dos
 * resultats: 200 € cap a l'estalvi comptaven com a estalvi si s'apuntaven a
 * Moviments i no si es feien aquí. A més, en importar l'extracte no es
 * reconeixien, i el saldo es movia dues vegades. Les d'abans continuen sortint
 * a la llista i es poden esborrar.
 */
async function handleSubmit(event) {
    event.preventDefault();
    const amount = parseFloat(document.getElementById('transfer-amount').value);
    const source = accountById(Number.parseInt(document.getElementById('transfer-source').value, 10));
    const destination = accountById(Number.parseInt(document.getElementById('transfer-destination').value, 10));
    if (!source || !destination) return;
    if ((Number.parseFloat(source.saldo_actual) || 0) < amount) {
        alert(t('transfers.insufficient-balance', { account: source.nom }));
        return;
    }

    const category = document.getElementById('transfer-category').value;
    const data = {
        type: 'EXPENSE',
        cost: amount,
        data: document.getElementById('transfer-date').value,
        empresa: destination.nom,
        descripcio_curta: document.getElementById('transfer-description').value.trim(),
        account: { id: source.id },
        compte_contrapart_id: destination.id,
        ...(movesSavings() && category ? { categoria: category } : {})
    };

    try {
        await createTransaction(data);
        closeModal();
        await loadAccountsSelect();
        await loadTransfers();
    } catch (error) {
        alert(error.message || t('transfers.save-failed'));
    }
}
