import { formatCurrency, escapeHtml } from '../../api.js';
import { t, formatDate } from '../../i18n.js';
import { equalShare, splitBalance, likelyDebtor } from '../../sharedExpense.js';

/**
 * Els dos formularis d'una despesa compartida: compartir un pagament (el sopar
 * de 50 € on Joan em deu 15 € i la Marta 10 €, amb els Bizums que ja han
 * arribat) i vincular un Bizum que arriba tard al deute que torna.
 *
 * Els fan servir Transaccions, on es desa de seguida, i la revisió d'un
 * extracte, on es guarda a les files fins que es confirma la importació. Per
 * això no criden l'API: qui els obre diu què vol dir desar.
 */

/** El que no deixa desar un repartiment, en paraules (splitBalance). */
const PROBLEM_KEYS = {
    'no-debtors': 'shared.problem-no-debtors',
    'name-missing': 'shared.problem-name-missing',
    'name-twice': 'shared.problem-name-twice',
    'amount-invalid': 'shared.problem-amount-invalid',
    'repaid-too-much': 'shared.problem-repaid-too-much'
};

/**
 * @param save   async (pagament, { nom, deutors: [{ nom, import, cobraments }] }) => desa-ho;
 *               si llança, el missatge surt al formulari
 * @param remove async (pagament) => desfà l'agrupació; només a la revisió, abans d'importar
 * @returns open(pagament, { candidates, people, current }) on cada candidat és
 *          { key, data, empresa, cost }, people les persones que ja hi ha i
 *          current { nom, deutors } si ja estava compartit
 */
export function setUpSharedExpenseEditor(container, { save, remove = null }) {
    container.insertAdjacentHTML('beforeend', `
        <div id="shared-modal" class="fixed inset-0 bg-black/50 hidden items-center justify-center z-50 p-4">
            <div class="bg-white dark:bg-slate-800 rounded-2xl p-6 w-full max-w-lg max-h-full overflow-y-auto">
                <h3 class="text-xl font-bold mb-1">${t('shared.title')}</h3>
                <p id="shared-summary" class="text-sm font-medium mb-1"></p>
                <p class="text-xs text-gray-500 dark:text-slate-400 mb-4">${t('shared.hint')}</p>
                <div class="space-y-3">
                    <div>
                        <label class="block text-sm font-medium mb-1" for="shared-name">${t('shared.name')}</label>
                        <input type="text" id="shared-name" maxlength="150" class="form-control" placeholder="${t('shared.name-placeholder')}">
                    </div>
                    <div>
                        <p class="block text-sm font-medium mb-1">${t('shared.debtors')}</p>
                        <p class="text-xs text-gray-500 dark:text-slate-400 mb-2">${t('shared.debtors-hint')}</p>
                        <div id="shared-debtors" class="space-y-2"></div>
                        <datalist id="shared-people-options"></datalist>
                        <div class="flex flex-wrap gap-2 mt-2">
                            <button type="button" id="shared-add-person" class="btn btn-sm btn-outline">${t('shared.add-person')}</button>
                            <button type="button" id="shared-equal" class="btn btn-sm btn-outline">${t('shared.split-equally')}</button>
                        </div>
                    </div>
                    <p id="shared-mine" class="text-sm font-medium"></p>
                    <div>
                        <p class="block text-sm font-medium mb-1">${t('shared.repayments')}</p>
                        <p class="text-xs text-gray-500 dark:text-slate-400 mb-2">${t('shared.repayments-hint')}</p>
                        <div id="shared-candidates" class="space-y-1 max-h-56 overflow-y-auto"></div>
                    </div>
                    <p id="shared-balance" class="text-sm font-medium"></p>
                    <p id="shared-error" class="text-error text-sm hidden"></p>
                </div>
                <div class="flex flex-wrap gap-2 justify-between mt-4">
                    <button type="button" id="shared-remove" class="btn btn-outline hidden">${t('shared.remove')}</button>
                    <div class="flex gap-2 ml-auto">
                        <button type="button" id="shared-cancel" class="btn btn-outline">${t('common.cancel')}</button>
                        <button type="button" id="shared-save" class="btn btn-primary">${t('shared.save')}</button>
                    </div>
                </div>
            </div>
        </div>
    `);

    const modal = document.getElementById('shared-modal');
    const nameInput = document.getElementById('shared-name');
    const debtorsList = document.getElementById('shared-debtors');
    const candidatesList = document.getElementById('shared-candidates');
    const error = document.getElementById('shared-error');
    const saveButton = document.getElementById('shared-save');
    let current = null;
    let candidates = [];
    // El que hi ha al formulari: qui deu què, i de qui és cada Bizum marcat.
    let debtors = [];
    const chosen = new Map();

    const close = () => {
        modal.classList.add('hidden');
        modal.classList.remove('flex');
        current = null;
    };

    const debtorLabel = (index) => debtors[index]?.nom?.trim() || t('shared.person-number', { number: index + 1 });

    function renderDebtors() {
        debtorsList.innerHTML = debtors.map((debtor, index) => `
            <div class="flex gap-2 items-center" data-debtor="${index}">
                <input type="text" class="form-control flex-1 min-w-0" data-field="nom" maxlength="150" list="shared-people-options"
                       value="${escapeHtml(debtor.nom)}" placeholder="${t('shared.person-placeholder')}"
                       aria-label="${t('shared.person-name')}">
                <input type="number" class="form-control w-28" data-field="import" min="0.01" step="0.01"
                       value="${escapeHtml(String(debtor.import))}" aria-label="${t('shared.person-amount')}">
                <button type="button" class="btn btn-sm btn-outline" data-remove-debtor="${index}"
                        title="${t('shared.remove-person')}" ${debtors.length === 1 ? 'disabled' : ''}>
                    <span class="material-symbols-outlined text-sm">close</span>
                </button>
            </div>`).join('');
    }

    function renderCandidates() {
        candidatesList.innerHTML = candidates.length === 0
            ? `<p class="text-sm text-gray-500 dark:text-slate-400">${t('shared.no-candidates')}</p>`
            : candidates.map(candidate => {
                const key = String(candidate.key);
                const isChosen = chosen.has(key);
                return `
                <div class="flex flex-wrap items-center gap-2 text-sm">
                    <label class="flex items-center gap-2 flex-1 min-w-0">
                        <input type="checkbox" data-candidate value="${escapeHtml(key)}" ${isChosen ? 'checked' : ''}>
                        <span class="truncate">${escapeHtml(formatDate(candidate.data))} · ${escapeHtml(candidate.empresa || t('common.unknown'))}</span>
                        <span class="ml-auto text-success">+${escapeHtml(formatCurrency(candidate.cost))}</span>
                    </label>
                    ${isChosen ? `
                        <select class="form-control w-36" data-candidate-debtor="${escapeHtml(key)}" aria-label="${t('shared.repayment-from')}">
                            ${debtors.map((debtor, index) => `<option value="${index}" ${chosen.get(key) === index ? 'selected' : ''}>${escapeHtml(debtorLabel(index))}</option>`).join('')}
                        </select>` : ''}
                </div>`;
            }).join('');
    }

    const repayments = () => [...chosen.entries()].map(([key, debtor]) => ({
        debtor,
        cost: candidates.find(candidate => String(candidate.key) === key)?.cost
    }));

    /** La meva part, i si es pot desar: el mateix criteri que el backend. */
    function refresh() {
        if (!current) return;
        const balance = splitBalance(current.cost, debtors, repayments());

        const mine = document.getElementById('shared-mine');
        mine.textContent = balance.mine >= 0
            ? t('shared.mine-line', { amount: formatCurrency(balance.mine) })
            : t('shared.over-total', { owed: formatCurrency(balance.owed), total: formatCurrency(current.cost) });
        mine.classList.toggle('text-error', balance.mine < 0);

        document.getElementById('shared-balance').textContent = t('shared.balance', {
            repaid: formatCurrency(balance.repaid),
            pending: formatCurrency(Math.max(0, balance.owed - balance.repaid))
        });

        // Passar-se del total ja ho diu la línia de la meva part.
        const problem = balance.problem && balance.problem !== 'over-total' ? t(PROBLEM_KEYS[balance.problem]) : '';
        error.textContent = problem;
        error.classList.toggle('hidden', !problem);
        saveButton.disabled = Boolean(balance.problem);
    }

    debtorsList.addEventListener('input', (event) => {
        const row = event.target.closest('[data-debtor]');
        if (!row) return;
        debtors[Number(row.dataset.debtor)][event.target.dataset.field] = event.target.value;
        // El nom surt al desplegable de cada Bizum.
        if (event.target.dataset.field === 'nom') {
            candidatesList.querySelectorAll('select[data-candidate-debtor] option').forEach(option => {
                option.textContent = debtorLabel(Number(option.value));
            });
        }
        refresh();
    });
    debtorsList.addEventListener('click', (event) => {
        const button = event.target.closest('[data-remove-debtor]');
        if (!button || debtors.length === 1) return;
        const removed = Number(button.dataset.removeDebtor);
        debtors.splice(removed, 1);
        // Els Bizums de qui es treu tornen a quedar sense triar; els de després, una fila amunt.
        for (const [key, debtor] of [...chosen.entries()]) {
            if (debtor === removed) chosen.delete(key);
            else if (debtor > removed) chosen.set(key, debtor - 1);
        }
        renderDebtors();
        renderCandidates();
        refresh();
    });
    document.getElementById('shared-add-person').addEventListener('click', () => {
        debtors.push({ nom: '', import: '' });
        renderDebtors();
        renderCandidates();
        refresh();
        debtorsList.querySelector(`[data-debtor="${debtors.length - 1}"] input[data-field="nom"]`)?.focus();
    });
    // A parts iguals entre jo i les persones de la llista; el cèntim que no es
    // reparteix és meu. Després es pot retocar cada import.
    document.getElementById('shared-equal').addEventListener('click', () => {
        if (!current) return;
        const { each } = equalShare(current.cost, debtors.length + 1);
        debtors.forEach(debtor => { debtor.import = each.toFixed(2); });
        renderDebtors();
        refresh();
    });

    candidatesList.addEventListener('change', (event) => {
        if (event.target.matches('input[data-candidate]')) {
            const key = event.target.value;
            if (event.target.checked) {
                const cost = candidates.find(candidate => String(candidate.key) === key)?.cost;
                chosen.set(key, likelyDebtor(cost, debtors, new Set(chosen.values())));
            } else {
                chosen.delete(key);
            }
            renderCandidates();
        } else if (event.target.matches('select[data-candidate-debtor]')) {
            chosen.set(event.target.dataset.candidateDebtor, Number(event.target.value));
        }
        refresh();
    });

    document.getElementById('shared-cancel').addEventListener('click', close);
    modal.addEventListener('click', (event) => {
        if (event.target.id === 'shared-modal') close();
    });

    saveButton.addEventListener('click', async () => {
        error.classList.add('hidden');
        saveButton.disabled = true;
        try {
            await save(current, {
                nom: nameInput.value.trim(),
                deutors: debtors.map((debtor, index) => ({
                    nom: debtor.nom.trim(),
                    import: Number.parseFloat(debtor.import),
                    cobraments: [...chosen.entries()].filter(([, debtorIndex]) => debtorIndex === index).map(([key]) => key)
                }))
            });
            close();
        } catch (failure) {
            error.textContent = failure.message || t('shared.save-failed');
            error.classList.remove('hidden');
            saveButton.disabled = false;
        }
    });

    document.getElementById('shared-remove').addEventListener('click', async () => {
        if (!remove) return;
        await remove(current);
        close();
    });

    return function open(payment, { candidates: offered = [], people = [], current: existing = null } = {}) {
        current = payment;
        candidates = offered;
        error.classList.add('hidden');

        document.getElementById('shared-summary').textContent = t('shared.summary', {
            company: payment.empresa || t('common.unknown'),
            date: formatDate(payment.data),
            amount: formatCurrency(payment.cost)
        });
        document.getElementById('shared-people-options').innerHTML = people
            .map(person => `<option value="${escapeHtml(person.nom)}"></option>`).join('');
        nameInput.value = existing?.nom ?? (payment.empresa || '');

        chosen.clear();
        if (existing?.deutors?.length) {
            debtors = existing.deutors.map(debtor => ({ nom: debtor.nom, import: Number(debtor.import).toFixed(2) }));
            existing.deutors.forEach((debtor, index) => (debtor.cobraments || []).forEach(key => chosen.set(String(key), index)));
        } else {
            // Per començar, una persona i la meitat per a cadascú.
            debtors = [{ nom: '', import: equalShare(payment.cost, 2).each.toFixed(2) }];
        }

        renderDebtors();
        renderCandidates();
        document.getElementById('shared-remove').classList.toggle('hidden', !(remove && existing));
        refresh();
        modal.classList.remove('hidden');
        modal.classList.add('flex');
        nameInput.focus();
    };
}

/**
 * El Bizum que arriba tard: a quin deute va. Les opcions són els deutes que
 * em deuen i no estan saldats, i a la revisió, també les despeses compartides
 * del mateix extracte.
 *
 * @param save   async (ingrés, valor de l'opció triada) => desa-ho
 * @param remove async (ingrés) => el desvincula; només a la revisió
 * @returns open(ingrés, { choices: [{ value, label }], current })
 */
export function setUpRepaymentPicker(container, { save, remove = null }) {
    container.insertAdjacentHTML('beforeend', `
        <div id="repayment-modal" class="fixed inset-0 bg-black/50 hidden items-center justify-center z-50 p-4">
            <div class="bg-white dark:bg-slate-800 rounded-2xl p-6 w-full max-w-md max-h-full overflow-y-auto">
                <h3 class="text-xl font-bold mb-1">${t('shared.repay-title')}</h3>
                <p id="repayment-summary" class="text-sm font-medium mb-1"></p>
                <p class="text-xs text-gray-500 dark:text-slate-400 mb-4">${t('shared.repay-hint')}</p>
                <label class="block text-sm font-medium mb-1" for="repayment-debt">${t('shared.repay-debt')}</label>
                <select id="repayment-debt" class="form-control"></select>
                <p id="repayment-error" class="text-error text-sm hidden mt-2"></p>
                <div class="flex flex-wrap gap-2 justify-between mt-4">
                    <button type="button" id="repayment-remove" class="btn btn-outline hidden">${t('shared.repay-remove')}</button>
                    <div class="flex gap-2 ml-auto">
                        <button type="button" id="repayment-cancel" class="btn btn-outline">${t('common.cancel')}</button>
                        <button type="button" id="repayment-save" class="btn btn-primary">${t('shared.repay-save')}</button>
                    </div>
                </div>
            </div>
        </div>
    `);

    const modal = document.getElementById('repayment-modal');
    const select = document.getElementById('repayment-debt');
    const error = document.getElementById('repayment-error');
    let current = null;

    const close = () => {
        modal.classList.add('hidden');
        modal.classList.remove('flex');
        current = null;
    };

    document.getElementById('repayment-cancel').addEventListener('click', close);
    modal.addEventListener('click', (event) => {
        if (event.target.id === 'repayment-modal') close();
    });

    document.getElementById('repayment-save').addEventListener('click', async () => {
        error.classList.add('hidden');
        try {
            await save(current, select.value);
            close();
        } catch (failure) {
            error.textContent = failure.message || t('shared.save-failed');
            error.classList.remove('hidden');
        }
    });

    document.getElementById('repayment-remove').addEventListener('click', async () => {
        if (!remove) return;
        await remove(current);
        close();
    });

    return function open(income, { choices = [], current: selected = null } = {}) {
        current = income;
        error.classList.add('hidden');
        document.getElementById('repayment-summary').textContent = t('shared.summary', {
            company: income.empresa || t('common.unknown'),
            date: formatDate(income.data),
            amount: formatCurrency(income.cost)
        });
        select.innerHTML = choices
            .map(choice => `<option value="${escapeHtml(String(choice.value))}">${escapeHtml(choice.label)}</option>`)
            .join('');
        if (selected !== null) select.value = String(selected);
        document.getElementById('repayment-save').disabled = choices.length === 0;
        document.getElementById('repayment-remove').classList.toggle('hidden', !(remove && selected !== null));
        modal.classList.remove('hidden');
        modal.classList.add('flex');
    };
}
