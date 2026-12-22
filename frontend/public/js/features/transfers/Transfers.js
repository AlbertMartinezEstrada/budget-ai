import { getTransfers, createTransfer, deleteTransfer, getAccounts, formatCurrency, escapeHtml } from '../../api.js';
import { t, formatDate } from '../../i18n.js';
import { submitOnce } from '../../submitOnce.js';

export async function initTransfers(container) {
    container.innerHTML = `
        <div class="page-header flex justify-between items-center mb-6">
            <h2 class="text-2xl font-bold text-slate-800 dark:text-slate-100">${t('nav.transfers')}</h2>
            <button id="add-transfer-btn" class="bg-primary text-white px-4 py-2 rounded-2xl hover:bg-primary/90 flex items-center gap-2">
                <span class="material-symbols-outlined">add</span>
                ${t('transfers.add')}
            </button>
        </div>
        <div id="transfers-list" class="space-y-4"></div>

        <!-- Modal -->
        <div id="transfer-modal" class="fixed inset-0 bg-black/50 hidden items-center justify-center z-50 p-4">
            <div class="bg-white dark:bg-slate-800 rounded-3xl p-6 w-full max-w-md max-h-full overflow-y-auto">
                <h3 class="text-xl font-bold mb-4">${t('transfers.add')}</h3>
                <form id="transfer-form" class="space-y-4">
                    <div>
                        <label class="block text-sm font-medium mb-1" for="transfer-source">${t('transfers.source')}</label>
                        <select id="transfer-source" required class="w-full px-3 py-2 border rounded-2xl"></select>
                    </div>
                    <div>
                        <label class="block text-sm font-medium mb-1" for="transfer-destination">${t('transfers.destination')}</label>
                        <select id="transfer-destination" required class="w-full px-3 py-2 border rounded-2xl"></select>
                    </div>
                    <div>
                        <label class="block text-sm font-medium mb-1" for="transfer-amount">${t('common.amount')}</label>
                        <input type="number" id="transfer-amount" step="0.01" required class="w-full px-3 py-2 border rounded-2xl">
                    </div>
                    <div>
                        <label class="block text-sm font-medium mb-1" for="transfer-date">${t('common.date')}</label>
                        <input type="date" id="transfer-date" required class="w-full px-3 py-2 border rounded-2xl">
                    </div>
                    <div>
                        <label class="block text-sm font-medium mb-1" for="transfer-description">${t('common.description')}</label>
                        <input type="text" id="transfer-description" class="w-full px-3 py-2 border rounded-2xl">
                    </div>
                    <div class="flex gap-2 justify-end">
                        <button type="button" id="cancel-btn" class="px-4 py-2 border rounded-2xl hover:bg-gray-50 dark:hover:bg-slate-700">${t('common.cancel')}</button>
                        <button type="submit" class="bg-primary text-white px-4 py-2 rounded-2xl hover:bg-primary/90">${t('common.save')}</button>
                    </div>
                </form>
            </div>
        </div>
    `;

    await loadAccountsSelect();
    await loadTransfers();

    const today = new Date().toISOString().split('T')[0];
    document.getElementById('transfer-date').value = today;

    document.getElementById('add-transfer-btn').addEventListener('click', () => openModal());
    document.getElementById('cancel-btn').addEventListener('click', () => closeModal());
    document.getElementById('transfer-form').addEventListener('submit', submitOnce(handleSubmit));
    document.getElementById('transfers-list').addEventListener('click', handleListClick);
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
    } catch (error) {
        console.error('Error loading accounts:', error);
    }
}

async function loadTransfers() {
    try {
        const transfers = await getTransfers();
        renderTransfers(transfers);
    } catch (error) {
        console.error('Error loading transfers:', error);
        document.getElementById('transfers-list').innerHTML = `<p class="text-red-600">${t('transfers.load-failed')}</p>`;
    }
}

function renderTransfers(transfers) {
    const container = document.getElementById('transfers-list');
    if (!transfers || transfers.length === 0) {
        container.innerHTML = `<p class="text-gray-500 dark:text-slate-400 text-center py-8">${t('transfers.empty')}</p>`;
        return;
    }

    container.innerHTML = transfers.map(transfer => `
        <div class="bg-white dark:bg-slate-800 rounded-3xl p-4 shadow-xs border border-slate-200 dark:border-slate-700 flex items-center justify-between">
            <div class="flex items-center gap-4">
                <div class="w-10 h-10 rounded-full bg-blue-100 flex items-center justify-center">
                    <span class="material-symbols-outlined text-blue-600">swap_horiz</span>
                </div>
                <div>
                    <div class="font-medium">${escapeHtml(transfer.sourceAccount?.nom || t('transfers.source-fallback'))} → ${escapeHtml(transfer.destinationAccount?.nom || t('transfers.destination-fallback'))}</div>
                    <div class="text-sm text-gray-500 dark:text-slate-400">${formatDate(transfer.data)} ${transfer.descripcio ? '- ' + escapeHtml(transfer.descripcio) : ''}</div>
                </div>
            </div>
            <div class="flex items-center gap-3">
                <span class="text-lg font-bold text-slate-800 dark:text-slate-100">${formatCurrency(transfer.import)}</span>
                <button data-action="delete" data-id="${transfer.id}" class="p-1 hover:bg-red-50 text-red-600 rounded-lg" title="${t('common.delete')}">
                    <span class="material-symbols-outlined text-sm">delete</span>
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
    document.getElementById('transfer-date').value = new Date().toISOString().split('T')[0];
}

async function handleListClick(event) {
    const button = event.target.closest('button[data-action="delete"]');
    if (!button) return;

    const id = Number.parseInt(button.dataset.id, 10);
    if (!Number.isInteger(id)) return;
    if (!confirm(t('transfers.delete-confirm'))) return;

    try {
        await deleteTransfer(id);
        await loadTransfers();
        await loadAccountsSelect();
    } catch (error) {
        alert(error.message || t('transfers.delete-failed'));
    }
}

async function handleSubmit(event) {
    event.preventDefault();
    // Els comptes van com a "sourceAccount"/"destinationAccount": són els noms
    // de camp del model Transfer, que no porta @JsonProperty. Abans s'enviaven
    // "account_origen_id"/"account_desti_id", que són els noms de les columnes
    // de la base de dades; Jackson els descartava i el backend responia que
    // faltaven els comptes, o sigui que crear una transferència no funcionava.
    const data = {
        sourceAccount: { id: parseInt(document.getElementById('transfer-source').value) },
        destinationAccount: { id: parseInt(document.getElementById('transfer-destination').value) },
        import: parseFloat(document.getElementById('transfer-amount').value),
        data: document.getElementById('transfer-date').value,
        descripcio: document.getElementById('transfer-description').value
    };

    try {
        await createTransfer(data);
        closeModal();
        await loadTransfers();
        await loadAccountsSelect();
    } catch (error) {
        alert(error.message || t('transfers.save-failed'));
    }
}