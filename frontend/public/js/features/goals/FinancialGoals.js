import { getGoals, createGoal, updateGoal, deleteGoal, addAmountToGoal, formatCurrency, escapeHtml } from '../../api.js';
import { t, formatDate, formatPercent } from '../../i18n.js';
import { submitOnce } from '../../submitOnce.js';

export async function initGoals(container) {
    container.innerHTML = `
        <div class="page-header">
            <p class="page-subtitle">${t('goals.subtitle')}</p>
            <button id="add-goal-btn" class="btn btn-primary">
                <span class="material-symbols-outlined">add</span>
                ${t('goals.add')}
            </button>
        </div>
        <div id="goals-list" class="grid grid-cols-1 md:grid-cols-2 lg:grid-cols-3 gap-4">
            <div class="text-center py-8 text-slate-500 dark:text-slate-400">${t('common.loading')}</div>
        </div>

        <!-- Modal -->
        <div id="goal-modal" class="fixed inset-0 bg-black/50 hidden items-center justify-center z-50 p-4">
            <div class="bg-white dark:bg-slate-800 rounded-2xl p-6 w-full max-w-md max-h-full overflow-y-auto">
                <h3 class="text-xl font-bold mb-4" id="modal-title">${t('goals.add')}</h3>
                <form id="goal-form" class="space-y-4">
                    <input type="hidden" id="goal-id">
                    <div>
                        <label class="block text-sm font-medium mb-1" for="goal-name">${t('common.name')}</label>
                        <input type="text" id="goal-name" required maxlength="150" class="form-control">
                    </div>
                    <div>
                        <label class="block text-sm font-medium mb-1" for="goal-target">${t('goals.target')}</label>
                        <input type="number" id="goal-target" step="0.01" min="0.01" required class="form-control">
                    </div>
                    <div id="goal-saved-wrapper">
                        <label class="block text-sm font-medium mb-1" for="goal-saved">${t('goals.saved')}</label>
                        <input type="number" id="goal-saved" step="0.01" min="0" class="form-control">
                    </div>
                    <div>
                        <label class="block text-sm font-medium mb-1" for="goal-deadline">${t('goals.deadline')}</label>
                        <input type="date" id="goal-deadline" class="form-control">
                    </div>
                    <div class="flex gap-2 justify-end">
                        <button type="button" id="cancel-btn" class="btn btn-outline">${t('common.cancel')}</button>
                        <button type="submit" class="btn btn-primary">${t('common.save')}</button>
                    </div>
                </form>
            </div>
        </div>
    `;

    loadGoals();

    document.getElementById('add-goal-btn').addEventListener('click', () => openModal());
    document.getElementById('cancel-btn').addEventListener('click', closeModal);
    document.getElementById('goal-modal').addEventListener('click', (event) => {
        if (event.target.id === 'goal-modal') closeModal();
    });
    document.getElementById('goal-form').addEventListener('submit', submitOnce(handleSubmit));
    document.getElementById('goals-list').addEventListener('click', handleListClick);
}

let loadedGoals = [];

async function loadGoals() {
    try {
        const goals = await getGoals();
        loadedGoals = goals || [];
        renderGoals(goals);
    } catch (error) {
        console.error('Error carregant objectius:', error);
        document.getElementById('goals-list').innerHTML = `
            <div class="text-center py-8 text-red-600">${t('goals.load-failed')}</div>
        `;
    }
}

function renderGoals(goals) {
    const container = document.getElementById('goals-list');
    if (!goals || goals.length === 0) {
        container.innerHTML = `<div class="empty-state">${t('goals.empty')}</div>`;
        return;
    }

    container.innerHTML = goals.map(goal => {
        const target = goal.quantitat_objectiu || 0;
        const current = goal.quantitat_actual || 0;
        const progress = target > 0 ? (current / target * 100) : 0;
        return `
            <div class="bg-white dark:bg-slate-800 rounded-2xl p-4 shadow-xs border">
                <div class="flex justify-between items-start mb-2">
                    <h3 class="font-semibold wrap-anywhere">${escapeHtml(goal.nom)}</h3>
                    <div class="flex gap-1 shrink-0 -mt-1 -mr-1">
                        <button data-action="edit" data-id="${goal.id}" class="icon-btn" title="${t('common.edit')}">
                            <span class="material-symbols-outlined">edit</span>
                        </button>
                        <button data-action="delete" data-id="${goal.id}" class="icon-btn icon-btn-danger" title="${t('common.delete')}">
                            <span class="material-symbols-outlined">delete</span>
                        </button>
                    </div>
                </div>
                <div class="text-2xl font-bold text-primary mb-2">${formatCurrency(current)} / ${formatCurrency(target)}</div>
                <div class="w-full bg-gray-200 dark:bg-slate-700 rounded-full h-2 mb-2">
                    <div class="bg-primary h-2 rounded-full" style="width: ${Math.min(progress, 100)}%"></div>
                </div>
                <div class="text-sm text-slate-500 dark:text-slate-400">${escapeHtml(t('goals.progress', { percent: formatPercent(progress) }))}</div>
                ${goal.data_objectiu ? `<div class="text-xs text-slate-500 mt-1">${escapeHtml(t('goals.deadline-on', { date: formatDate(goal.data_objectiu) }))}</div>` : ''}
                <button data-action="add-amount" data-id="${goal.id}" class="mt-2 text-sm text-primary hover:underline">${t('goals.add-amount')}</button>
            </div>
        `;
    }).join('');
}

function openModal(goal = null) {
    document.getElementById('modal-title').textContent = t(goal ? 'goals.edit-title' : 'goals.add');
    document.getElementById('goal-id').value = goal?.id || '';
    document.getElementById('goal-name').value = goal?.nom || '';
    document.getElementById('goal-target').value = goal?.quantitat_objectiu || '';
    // Una meta nova comença de zero: el que ja hi ha s'afegeix des de la targeta.
    document.getElementById('goal-saved-wrapper').classList.toggle('hidden', !goal);
    document.getElementById('goal-saved').value = goal?.quantitat_actual ?? '';
    document.getElementById('goal-deadline').value = goal?.data_objectiu || '';
    document.getElementById('goal-modal').classList.remove('hidden');
    document.getElementById('goal-modal').classList.add('flex');
}

function closeModal() {
    document.getElementById('goal-modal').classList.add('hidden');
    document.getElementById('goal-modal').classList.remove('flex');
}

async function handleSubmit(event) {
    event.preventDefault();
    const id = document.getElementById('goal-id').value;
    // Els noms han de coincidir amb els @JsonProperty de FinancialGoal:
    // "nom" i "quantitat_objectiu" són NOT NULL a la base de dades.
    const data = {
        nom: document.getElementById('goal-name').value,
        quantitat_objectiu: parseFloat(document.getElementById('goal-target').value),
        data_objectiu: document.getElementById('goal-deadline').value || null
    };
    if (id) {
        data.quantitat_actual = parseFloat(document.getElementById('goal-saved').value) || 0;
        // Una data buida, en una actualització parcial, vol dir «no la toquis».
        data.treure_data_objectiu = data.data_objectiu === null;
    }

    try {
        if (id) {
            await updateGoal(parseInt(id), data);
        } else {
            await createGoal(data);
        }
        closeModal();
        await loadGoals();
    } catch (error) {
        alert(t('goals.save-failed', { message: error.message }));
    }
}

async function handleListClick(event) {
    const button = event.target.closest('button[data-action]');
    if (!button) return;

    const id = Number.parseInt(button.dataset.id, 10);
    if (!Number.isInteger(id)) return;

    if (button.dataset.action === 'edit') {
        const goal = loadedGoals.find(candidate => candidate.id === id);
        if (goal) openModal(goal);
        return;
    }

    if (button.dataset.action === 'delete') {
        if (!confirm(t('goals.delete-confirm'))) return;
        try {
            await deleteGoal(id);
            await loadGoals();
        } catch (error) {
            alert(t('goals.delete-failed', { message: error.message }));
        }
        return;
    }

    if (button.dataset.action === 'add-amount') {
        const input = prompt(t('goals.amount-prompt'));
        if (input === null) return;

        const amount = Number.parseFloat(input.replace(',', '.'));
        if (!Number.isFinite(amount) || amount <= 0) {
            alert(t('goals.amount-positive'));
            return;
        }

        try {
            await addAmountToGoal(id, amount);
            await loadGoals();
        } catch (error) {
            alert(error.message || t('goals.add-amount-failed'));
        }
    }
}