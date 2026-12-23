import {
    getDebts, createDebt, updateDebt, deleteDebt, removeDebtReceipt, restoreDebtReceipt,
    settleDebtManually, undoDebtManualSettlement, getPeople, getCategories, formatCurrency, escapeHtml
} from '../../api.js';
import { groupByPerson } from '../../debtLinks.js';
import { categoryOptions, leafCategories, EXPENSE_SECTIONS } from '../../categoryOptions.js';
import { isActiveReceipt, receiptLabel, receiptStatusLabel, samePeriod } from '../../debtReceipts.js';
import { t, formatDate } from '../../i18n.js';

/**
 * Deutes i préstecs, en els dos sentits.
 *
 * Aquesta vista només porta el compte de qui deu què i com s'ha de tornar. El
 * que ja s'ha retornat no s'escriu aquí: surt dels moviments vinculats al
 * deute, que es vinculen des de Transaccions. Així no hi ha dues xifres que
 * puguin deixar de quadrar. L'única excepció és marcar-lo com a pagat a mà
 * (un sopar que et tornen en efectiu): el backend ho guarda a part, sense
 * inventar-se cap moviment, i es pot desfer.
 *
 * Els deutes amb persona van en un bloc per persona; els que no en tenen, per
 * sentit, com sempre.
 */

/** Les claus dels textos que canvien segons qui deu a qui. */
const DIRECTIONS = {
    DEC: {
        titol: 'debts.direction-owe',
        buit: 'debts.empty-owe',
        pendent: 'debts.pending-owe',
        retornat: 'debts.repaid-owe',
        endarrerit: 'debts.next-overdue-owe',
        ara: 'debts.next-now-owe'
    },
    EM_DEUEN: {
        titol: 'debts.direction-owed',
        buit: 'debts.empty-owed',
        pendent: 'debts.pending-owed',
        retornat: 'debts.repaid-owed',
        endarrerit: 'debts.next-overdue-owed',
        ara: 'debts.next-now-owed'
    }
};

const FREQUENCIES = {
    SETMANAL: { etiqueta: 'debts.per-week', mesos: 0, setmanes: 1 },
    MENSUAL: { etiqueta: 'debts.per-month', mesos: 1, setmanes: 0 },
    TRIMESTRAL: { etiqueta: 'debts.per-quarter', mesos: 3, setmanes: 0 }
};

const RECEIPT_STATUS_CLASSES = {
    PAGAT: 'text-green-700',
    PARCIAL: 'text-orange-700',
    TOCA: 'text-primary font-medium',
    PENDENT: 'text-gray-500 dark:text-slate-400',
    ENDARRERIT: 'text-red-600',
    SALTAT: 'text-gray-500 dark:text-slate-400',
    DESCOMPTAT: 'text-gray-500 dark:text-slate-400'
};

const THIS_PERIOD = {
    SETMANAL: 'debts.this-week',
    MENSUAL: 'debts.this-month',
    TRIMESTRAL: 'debts.this-quarter'
};

const THAT_PERIOD = {
    SETMANAL: 'debts.that-week',
    MENSUAL: 'debts.that-month',
    TRIMESTRAL: 'debts.that-quarter'
};

/** On es reserva per defecte la quota d'un deute nou que dec. */
const DEFAULT_REPAYMENT_LEAF = 'Pagament de deutes';

let debts = [];
let categories = [];
let people = [];
const expandedDebts = new Set();
/** El rebut que s'està a punt de treure: { id, date }. */
let pendingRemoval = null;

export async function initDebts(container) {
    container.innerHTML = `
        <div class="page-header">
            <p class="page-subtitle">${t('debts.intro')}</p>
            <button id="add-debt-btn" class="btn btn-primary">
                <span class="material-symbols-outlined">add</span>
                ${t('debts.add')}
            </button>
        </div>

        <div id="debt-totals" class="grid grid-cols-1 md:grid-cols-2 gap-4 mb-6"></div>
        <div id="debts-list" class="space-y-8">
            <div class="text-center py-8 text-slate-500 dark:text-slate-400">${t('common.loading')}</div>
        </div>

        <div id="debt-modal" class="fixed inset-0 bg-black/50 hidden items-center justify-center z-50 p-4">
            <div class="bg-white dark:bg-slate-800 rounded-2xl p-6 w-full max-w-md max-h-full overflow-y-auto">
                <h3 class="text-xl font-bold mb-4" id="debt-modal-title">${t('debts.add')}</h3>
                <form id="debt-form" class="space-y-4">
                    <input type="hidden" id="debt-id">
                    <div>
                        <label class="block text-sm font-medium mb-1" for="debt-direction">${t('debts.who')}</label>
                        <select id="debt-direction" class="form-control">
                            <option value="DEC">${t('debts.direction-owe-option')}</option>
                            <option value="EM_DEUEN">${t('debts.direction-owed-option')}</option>
                        </select>
                    </div>
                    <div>
                        <label class="block text-sm font-medium mb-1" for="debt-person">${t('debts.person')}</label>
                        <input type="text" id="debt-person" maxlength="150" class="form-control" list="debt-people-options"
                               autocomplete="off" placeholder="${t('debts.person-placeholder')}">
                        <datalist id="debt-people-options"></datalist>
                    </div>
                    <div>
                        <label class="block text-sm font-medium mb-1" for="debt-name">${t('debts.name')}</label>
                        <input type="text" id="debt-name" maxlength="150" class="form-control" required
                               placeholder="${t('debts.name-placeholder')}">
                    </div>
                    <div class="grid grid-cols-2 gap-3">
                        <div>
                            <label class="block text-sm font-medium mb-1" for="debt-amount">${t('common.amount')}</label>
                            <input type="number" id="debt-amount" class="form-control" step="0.01" min="0.01" required>
                        </div>
                        <div>
                            <label class="block text-sm font-medium mb-1" for="debt-date">${t('debts.date')}</label>
                            <input type="date" id="debt-date" class="form-control" required>
                        </div>
                    </div>
                    <div>
                        <label class="block text-sm font-medium mb-1" for="debt-plan">${t('debts.plan')}</label>
                        <select id="debt-plan" class="form-control">
                            <option value="LLIURE">${t('debts.plan-free-option')}</option>
                            <option value="UNIC">${t('debts.plan-single-option')}</option>
                            <option value="QUOTES">${t('debts.plan-installments-option')}</option>
                        </select>
                    </div>
                    <div id="debt-single-fields" class="hidden">
                        <label class="block text-sm font-medium mb-1" for="debt-single-date">${t('debts.single-date')}</label>
                        <input type="date" id="debt-single-date" class="form-control">
                    </div>
                    <div id="debt-installment-fields" class="hidden space-y-3">
                        <div class="grid grid-cols-2 gap-3">
                            <div>
                                <label class="block text-sm font-medium mb-1" for="debt-installment">${t('debts.installment')}</label>
                                <input type="number" id="debt-installment" class="form-control" step="0.01" min="0.01">
                            </div>
                            <div>
                                <label class="block text-sm font-medium mb-1" for="debt-frequency">${t('debts.every')}</label>
                                <select id="debt-frequency" class="form-control">
                                    <option value="MENSUAL">${t('debts.every-month')}</option>
                                    <option value="SETMANAL">${t('debts.every-week')}</option>
                                    <option value="TRIMESTRAL">${t('debts.every-quarter')}</option>
                                </select>
                            </div>
                        </div>
                        <div>
                            <label class="block text-sm font-medium mb-1" for="debt-first-date">${t('debts.first-installment')}</label>
                            <input type="date" id="debt-first-date" class="form-control">
                        </div>
                    </div>
                    <p id="debt-plan-preview" class="text-sm text-slate-500 dark:text-slate-400 hidden"></p>
                    <div id="debt-category-field">
                        <label class="block text-sm font-medium mb-1" for="debt-category">${t('debts.reserve-in')}</label>
                        <select id="debt-category" class="form-control"></select>
                        <p class="text-xs text-slate-500 dark:text-slate-400 mt-1">${t('debts.reserve-hint')}</p>
                    </div>
                    <div>
                        <label class="block text-sm font-medium mb-1" for="debt-notes">${t('common.notes')}</label>
                        <input type="text" id="debt-notes" class="form-control" placeholder="${t('common.optional')}">
                    </div>
                    <p id="debt-form-error" class="text-error text-sm hidden"></p>
                    <div class="flex gap-2 justify-end">
                        <button type="button" id="debt-cancel" class="btn btn-outline">${t('common.cancel')}</button>
                        <button type="submit" class="btn btn-primary">${t('common.save')}</button>
                    </div>
                </form>
            </div>
        </div>

        <div id="receipt-modal" class="fixed inset-0 bg-black/50 hidden items-center justify-center z-50 p-4">
            <div class="bg-white dark:bg-slate-800 rounded-2xl p-6 w-full max-w-md max-h-full overflow-y-auto">
                <h3 class="text-xl font-bold mb-1" id="receipt-modal-title">${t('debts.remove-receipt-title')}</h3>
                <p class="text-sm text-slate-500 dark:text-slate-400 mb-4" id="receipt-modal-hint"></p>
                <div class="space-y-3">
                    <button type="button" data-receipt-choice="skip"
                            class="w-full text-left p-3 rounded-xl border hover:bg-gray-50 dark:hover:bg-slate-700">
                        <span class="font-medium block">${t('debts.skip')}</span>
                        <span class="text-sm text-slate-500 dark:text-slate-400 block" id="receipt-skip-hint"></span>
                    </button>
                    <button type="button" data-receipt-choice="discount"
                            class="w-full text-left p-3 rounded-xl border hover:bg-gray-50 dark:hover:bg-slate-700">
                        <span class="font-medium block">${t('debts.discount')}</span>
                        <span class="text-sm text-slate-500 dark:text-slate-400 block" id="receipt-discount-hint"></span>
                    </button>
                </div>
                <p id="receipt-modal-error" class="text-error text-sm hidden mt-3"></p>
                <div class="flex justify-end mt-4">
                    <button type="button" id="receipt-cancel" class="btn btn-outline">${t('common.cancel')}</button>
                </div>
            </div>
        </div>
    `;

    document.getElementById('add-debt-btn').addEventListener('click', () => openModal());
    document.getElementById('debt-cancel').addEventListener('click', closeModal);
    document.getElementById('debt-modal').addEventListener('click', (event) => {
        if (event.target.id === 'debt-modal') closeModal();
    });
    document.getElementById('debt-form').addEventListener('submit', handleSubmit);
    document.getElementById('debts-list').addEventListener('click', handleListClick);
    document.getElementById('receipt-cancel').addEventListener('click', closeReceiptModal);
    document.getElementById('receipt-modal').addEventListener('click', (event) => {
        if (event.target.id === 'receipt-modal') {
            closeReceiptModal();
            return;
        }
        const choice = event.target.closest('button[data-receipt-choice]');
        if (choice) removeReceipt(choice.dataset.receiptChoice === 'discount', choice);
    });
    for (const fieldId of ['debt-direction', 'debt-plan', 'debt-amount', 'debt-installment',
        'debt-frequency', 'debt-first-date', 'debt-single-date']) {
        document.getElementById(fieldId).addEventListener('input', refreshPlanFields);
    }

    try {
        categories = await getCategories();
        fillCategorySelect();
    } catch (error) {
        console.error('Error carregant categories:', error);
    }
    await loadDebts();
}

async function loadDebts() {
    try {
        [debts, people] = await Promise.all([getDebts(), getPeople().catch(() => people)]);
        fillPeopleOptions();
        render();
    } catch (error) {
        console.error('Error carregant deutes:', error);
        document.getElementById('debts-list').innerHTML = `
            <div class="text-center py-8 text-red-600">${escapeHtml(t('debts.load-failed', { message: error.message }))}</div>
        `;
    }
}

/**
 * Les fulles on té sentit reservar una quota: les de despesa.
 *
 * Una fulla d'ingressos no reserva res —el backend hi mira el que entra— i un
 * grup es tornaria a sumar pels seus fills, així que cap dels dos s'ofereix.
 */
function fillCategorySelect() {
    document.getElementById('debt-category').innerHTML = `<option value="-1">${t('debts.no-reserve')}</option>`
        + categoryOptions(categories, { sections: EXPENSE_SECTIONS });
}

function fillPeopleOptions() {
    document.getElementById('debt-people-options').innerHTML = people
        .map(person => `<option value="${escapeHtml(person.nom)}"></option>`).join('');
}

// ============ LLISTA ============

function render() {
    renderTotals();

    const { people: blocks, withoutPerson } = groupByPerson(debts);
    // Si tots els deutes tenen persona, les seccions per sentit només dirien "cap".
    const showDirections = withoutPerson.length > 0 || blocks.length === 0;
    const list = document.getElementById('debts-list');
    list.innerHTML = (blocks.length > 0 ? renderPeople(blocks) : '') + (!showDirections ? '' : Object.entries(DIRECTIONS).map(([direction, labels]) => {
        const ofDirection = withoutPerson.filter(debt => debt.direccio === direction);
        return `
            <section>
                <h3 class="text-lg font-semibold text-slate-800 dark:text-slate-100 mb-3">${t(labels.titol)}</h3>
                ${ofDirection.length === 0
                    ? `<p class="text-sm text-slate-500 dark:text-slate-400">${t(labels.buit)}</p>`
                    : `<div class="grid grid-cols-1 lg:grid-cols-2 gap-4 items-start">
                           ${ofDirection.map(renderCard).join('')}
                       </div>`}
            </section>
        `;
    }).join(''));
}

/** Un bloc per persona: què em deu i què li dec, i cada deute en una línia. */
function renderPeople(blocks) {
    return `
        <section>
            <h3 class="text-lg font-semibold text-slate-800 dark:text-slate-100 mb-3">${t('debts.people-title')}</h3>
            <div class="grid grid-cols-1 lg:grid-cols-2 gap-4 items-start">
                ${blocks.map(renderPersonBlock).join('')}
            </div>
        </section>
    `;
}

function renderPersonBlock(block) {
    const balances = [
        block.owedToMe > 0
            ? `<span class="text-green-700">${escapeHtml(t('debts.person-owes-me', { amount: formatCurrency(block.owedToMe) }))}</span>`
            : '',
        block.iOwe > 0
            ? `<span class="text-red-600">${escapeHtml(t('debts.person-i-owe', { amount: formatCurrency(block.iOwe) }))}</span>`
            : ''
    ].filter(Boolean);
    return `
        <div class="bg-white dark:bg-slate-800 rounded-2xl p-4 shadow-xs border" data-person="${block.person.id}">
            <div class="flex flex-wrap justify-between items-baseline gap-2 mb-2">
                <h4 class="font-semibold text-lg flex items-center gap-1">
                    <span class="material-symbols-outlined text-base" aria-hidden="true">person</span>
                    <span class="wrap-anywhere" data-person-name>${escapeHtml(block.person.nom)}</span>
                </h4>
                <div class="text-sm font-medium flex gap-3">
                    ${balances.length > 0 ? balances.join('') : `<span class="text-slate-500 dark:text-slate-400">${t('debts.person-even')}</span>`}
                </div>
            </div>
            <div class="divide-y divide-slate-100 dark:divide-slate-700/50">
                ${block.debts.map(renderPersonDebt).join('')}
            </div>
        </div>
    `;
}

/** «Sopar · 8 € de 8 €» amb les accions, i el detall a sota si s'obre. */
function renderPersonDebt(debt) {
    const labels = DIRECTIONS[debt.direccio] || DIRECTIONS.DEC;
    const amount = Number.parseFloat(debt.import) || 0;
    const pending = Number.parseFloat(debt.pendent) || 0;
    const overdue = Number.parseFloat(debt.endarrerit) || 0;
    const expanded = expandedDebts.has(debt.id);
    return `
        <div class="py-2" data-debt="${debt.id}">
            <div class="flex items-center gap-2">
                <div class="flex-1 min-w-0 ${debt.saldat ? 'opacity-60' : ''}">
                    <div class="font-medium truncate">${escapeHtml(debt.nom)}</div>
                    <div class="text-xs text-slate-500 dark:text-slate-400">
                        ${escapeHtml(t('debts.lent-on', { amount: formatCurrency(amount), date: formatDate(debt.data) }))}
                    </div>
                </div>
                <div class="text-right shrink-0 ${debt.saldat ? 'opacity-60' : ''}">
                    <div class="font-semibold ${debt.direccio === 'DEC' ? 'text-red-600' : 'text-green-700'}">${formatCurrency(pending)}</div>
                    <div class="text-xs text-slate-500 dark:text-slate-400">${t(labels.pendent)}</div>
                </div>
                <div class="flex items-center gap-1 shrink-0">
                    ${statusBadge(debt, overdue)}
                    ${debtActions(debt)}
                </div>
            </div>
            ${manualSettlementLine(debt)}
            <button data-action="toggle" data-id="${debt.id}" class="mt-1 text-xs text-primary hover:underline flex items-center gap-1">
                <span class="material-symbols-outlined text-sm">${expanded ? 'expand_less' : 'expand_more'}</span>
                ${t(expanded ? 'debts.hide' : 'debts.show-details')}
            </button>
            ${expanded ? renderDetails(debt) : ''}
        </div>
    `;
}

/** Marcar com a pagat (si encara queda res), editar i esborrar. */
function debtActions(debt) {
    return `
        ${debt.saldat ? '' : `
            <button data-action="settle" data-id="${debt.id}" class="icon-btn text-emerald-700"
                    title="${t('debts.mark-paid')}" aria-label="${t('debts.mark-paid')}">
                <span class="material-symbols-outlined">task_alt</span>
            </button>`}
        <button data-action="edit" data-id="${debt.id}" class="icon-btn" title="${t('common.edit')}">
            <span class="material-symbols-outlined">edit</span>
        </button>
        <button data-action="delete" data-id="${debt.id}" class="icon-btn icon-btn-danger" title="${t('common.delete')}">
            <span class="material-symbols-outlined">delete</span>
        </button>
    `;
}

/** Si s'ha marcat a mà: quan i quant sense moviment, i com desfer-ho. */
function manualSettlementLine(debt) {
    if (!debt.saldat_a_ma) return '';
    return `
        <div class="text-xs text-emerald-700 dark:text-emerald-300 mt-1 flex items-center gap-2">
            <span>${escapeHtml(t('debts.settled-manually', { date: formatDate(debt.saldat_a_ma), amount: formatCurrency(debt.pagat_a_ma) }))}</span>
            <button data-action="undo-settle" data-id="${debt.id}" class="text-primary hover:underline">${t('debts.undo-settle')}</button>
        </div>
    `;
}

function renderTotals() {
    const totalOf = (direction, field) => debts
        .filter(debt => debt.direccio === direction)
        .reduce((sum, debt) => sum + (Number.parseFloat(debt[field]) || 0), 0);

    document.getElementById('debt-totals').innerHTML = Object.entries(DIRECTIONS).map(([direction, labels]) => {
        const pending = totalOf(direction, 'pendent');
        const overdue = totalOf(direction, 'endarrerit');
        return `
            <div class="bg-white dark:bg-slate-800 rounded-2xl p-4 shadow-xs border">
                <div class="text-sm text-slate-500 dark:text-slate-400">${t(labels.titol)}</div>
                <div class="text-2xl font-bold ${direction === 'DEC' ? 'text-red-600' : 'text-green-700'}">
                    ${formatCurrency(pending)}
                </div>
                <div class="text-xs ${overdue > 0 ? 'text-red-600' : 'text-slate-500 dark:text-slate-400'}">
                    ${overdue > 0 ? escapeHtml(t('debts.overdue-amount', { amount: formatCurrency(overdue) })) : t('debts.up-to-date')}
                </div>
            </div>
        `;
    }).join('');
}

function renderCard(debt) {
    const labels = DIRECTIONS[debt.direccio] || DIRECTIONS.DEC;
    const amount = Number.parseFloat(debt.import) || 0;
    const repaid = Number.parseFloat(debt.retornat) || 0;
    const pending = Number.parseFloat(debt.pendent) || 0;
    const overdue = Number.parseFloat(debt.endarrerit) || 0;
    // El descomptat ja no s'ha de tornar: la barra va contra el que queda de deute.
    const discounted = Number.parseFloat(debt.descomptat) || 0;
    const owed = amount - discounted;
    const progress = owed > 0 ? Math.min((repaid / owed) * 100, 100) : 100;
    const expanded = expandedDebts.has(debt.id);

    return `
        <div class="bg-white dark:bg-slate-800 rounded-2xl p-4 shadow-xs border ${debt.saldat ? 'opacity-60' : ''}">
            <div class="flex flex-wrap justify-between items-start gap-2 mb-2">
                <!-- Al mòbil, les accions baixen de línia abans de tallar el nom. -->
                <div class="min-w-0" style="flex: 1 1 11rem;">
                    <h4 class="font-semibold truncate">${escapeHtml(debt.nom)}</h4>
                    <div class="text-xs text-slate-500 dark:text-slate-400">
                        ${escapeHtml(t('debts.lent-on', { amount: formatCurrency(amount), date: formatDate(debt.data) }))}
                    </div>
                </div>
                <div class="flex items-center gap-1 shrink-0">
                    ${statusBadge(debt, overdue)}
                    ${debtActions(debt)}
                </div>
            </div>

            <div class="text-xl font-bold mb-1">
                ${formatCurrency(pending)}
                <span class="text-sm font-normal text-slate-500 dark:text-slate-400">${t(labels.pendent)}</span>
            </div>
            <div class="w-full bg-gray-200 dark:bg-slate-700 rounded-full h-2 mb-1">
                <div class="bg-primary h-2 rounded-full" style="width: ${progress}%"></div>
            </div>
            <div class="text-xs text-slate-500 dark:text-slate-400 mb-3">
                ${escapeHtml(t(labels.retornat, { repaid: formatCurrency(repaid), amount: formatCurrency(amount) }))}
                ${discounted > 0 ? ` · ${escapeHtml(t('debts.discounted', { amount: formatCurrency(discounted) }))}` : ''}
                ${manualSettlementLine(debt)}
            </div>

            <div class="text-sm space-y-1">
                <div>${escapeHtml(describePlan(debt))}</div>
                ${nextPaymentLine(debt, labels)}
                ${debt.direccio === 'DEC' && debt.category && debt.forma_retorn !== 'LLIURE'
                    ? `<div class="text-xs text-slate-500 dark:text-slate-400">
                           ${escapeHtml(t('debts.reserved-in', { category: debt.category.nom }))}
                       </div>`
                    : ''}
                ${debt.notes ? `<div class="text-xs text-slate-500 dark:text-slate-400">${escapeHtml(debt.notes)}</div>` : ''}
            </div>

            <button data-action="toggle" data-id="${debt.id}" class="mt-3 text-sm text-primary hover:underline flex items-center gap-1">
                <span class="material-symbols-outlined text-base">${expanded ? 'expand_less' : 'expand_more'}</span>
                ${t(expanded ? 'debts.hide' : 'debts.show-details')}
            </button>
            ${expanded ? renderDetails(debt) : ''}
        </div>
    `;
}

function statusBadge(debt, overdue) {
    if (debt.saldat) {
        return `<span class="text-xs px-2 py-0.5 rounded-full bg-emerald-100 text-emerald-800 dark:bg-emerald-500/20 dark:text-emerald-300">${t('debts.settled')}</span>`;
    }
    if (overdue > 0) {
        return `<span class="text-xs px-2 py-0.5 rounded-full bg-red-100 text-red-700 dark:bg-red-500/20 dark:text-red-300">
                    ${escapeHtml(t('debts.overdue-amount', { amount: formatCurrency(overdue) }))}
                </span>`;
    }
    return '';
}

function describePlan(debt) {
    if (debt.forma_retorn === 'UNIC') {
        return t('debts.plan-single-on', { date: formatDate(debt.data_primer_pagament) });
    }
    if (debt.forma_retorn === 'QUOTES') {
        const frequency = FREQUENCIES[debt.frequencia] || FREQUENCIES.MENSUAL;
        const receipts = (debt.calendari || []).filter(isActiveReceipt);
        // Des del primer rebut que queda al calendari: si s'ha saltat el
        // primer, el pla comença el següent.
        const first = receipts[0]?.data || debt.data_primer_pagament;
        return t('debts.plan-installments', {
            amount: formatCurrency(debt.quota),
            frequency: t(frequency.etiqueta),
            from: fromReceipt(receiptLabel(first, debt.frequencia))
        }) + ' · ' + t('debts.receipt-count', { count: receipts.length });
    }
    return t('debts.plan-free');
}

/**
 * El que toca ara, en una frase. Els rebuts van per mes: el d'aquest mes
 * "toca", no va endarrerit fins que el mes s'acaba.
 */
function nextPaymentLine(debt, labels) {
    const next = debt.proper_pagament;
    if (!next || debt.saldat) return '';
    const frequency = debt.frequencia;
    const amount = formatCurrency(next.import);
    const label = receiptLabel(next.data, frequency);

    if (next.estat === 'ENDARRERIT') {
        return `<div class="text-red-600">${escapeHtml(t(labels.endarrerit, { amount, of: ofReceipt(label) }))}</div>`;
    }
    if (samePeriod(next.data, todayInputValue(), frequency)) {
        return `<div>${escapeHtml(t(labels.ara, { amount, period: t(THIS_PERIOD[frequency] || THIS_PERIOD.MENSUAL) }))}</div>`;
    }
    return `<div>${escapeHtml(t('debts.next-receipt', { receipt: label, amount }))}</div>`;
}

/**
 * "d'octubre del 2026", "de setembre del 2026": en català la preposició
 * s'apostrofa davant de vocal. Els altres idiomes tenen la mateixa frase a
 * les dues claus.
 */
const startsWithVowel = (label) => /^[aeiouàèéíòóú]/i.test(label);
const ofReceipt = (label) => t(startsWithVowel(label) ? 'debts.of-receipt-vowel' : 'debts.of-receipt', { receipt: label });
const fromReceipt = (label) => t(startsWithVowel(label) ? 'debts.from-receipt-vowel' : 'debts.from-receipt', { receipt: label });

/** L'estat d'un rebut, amb el que en falta o el que hi sobra si cal dir-ho. */
function receiptStatusText(receipt, frequency) {
    const amount = Number.parseFloat(receipt.import) || 0;
    const paid = Number.parseFloat(receipt.pagat) || 0;
    const text = receiptStatusLabel(receipt.estat, frequency);
    if ((receipt.estat === 'PARCIAL' || receipt.estat === 'ENDARRERIT') && paid > 0) {
        return t('debts.status-missing', { status: text, amount: formatCurrency(amount - paid) });
    }
    // El que sobra no avança els rebuts següents: en treu del final.
    if (receipt.estat === 'PAGAT' && paid - amount >= 0.01) {
        return t('debts.status-extra', { status: text, amount: formatCurrency(paid - amount) });
    }
    return text;
}

function receiptAction(debt, receipt, label) {
    if (receipt.eliminable) {
        return `<button data-action="remove-receipt" data-id="${debt.id}" data-date="${escapeHtml(receipt.data)}"
                        class="flex rounded-lg text-slate-500 hover:text-red-600 hover:bg-red-50 dark:hover:bg-red-500/10"
                        title="${escapeHtml(t('debts.remove-receipt', { of: ofReceipt(label) }))}" aria-label="${escapeHtml(t('debts.remove-receipt', { of: ofReceipt(label) }))}">
                    <span class="material-symbols-outlined text-base leading-none">close</span>
                </button>`;
    }
    if (!isActiveReceipt(receipt)) {
        return `<button data-action="restore-receipt" data-id="${debt.id}" data-date="${escapeHtml(receipt.data)}"
                        class="flex rounded-lg text-slate-500 hover:text-primary hover:bg-gray-100 dark:hover:bg-slate-700"
                        title="${t('debts.restore-title')}" aria-label="${escapeHtml(t('debts.restore-receipt', { of: ofReceipt(label) }))}">
                    <span class="material-symbols-outlined text-base leading-none">undo</span>
                </button>`;
    }
    return '';
}

function renderReceipt(debt, receipt) {
    const frequency = debt.frequencia;
    const removed = !isActiveReceipt(receipt);
    const label = receiptLabel(receipt.data, frequency);
    const classes = RECEIPT_STATUS_CLASSES[receipt.estat] || RECEIPT_STATUS_CLASSES.PENDENT;
    return `
        <div class="flex items-center gap-2 py-1 text-sm ${removed ? 'opacity-60' : ''}">
            <span class="flex-1 min-w-0 ${removed ? 'line-through' : ''}" title="${escapeHtml(formatDate(receipt.data))}">
                ${escapeHtml(label)}
            </span>
            <span class="shrink-0 w-20 text-right">${receipt.estat === 'SALTAT' ? '' : formatCurrency(receipt.import)}</span>
            <span class="shrink-0 w-32 sm:w-44 text-right text-xs sm:text-sm ${classes}">
                ${escapeHtml(receiptStatusText(receipt, frequency))}
            </span>
            <span class="shrink-0 w-6 h-6 flex items-center justify-end">${receiptAction(debt, receipt, label)}</span>
        </div>`;
}

function renderDetails(debt) {
    const schedule = debt.calendari || [];
    const movements = debt.moviments || [];

    return `
        <div class="mt-3 pt-3 border-t border-slate-200 dark:border-slate-700 space-y-4">
            ${schedule.length > 0 ? `
                <div>
                    <div class="text-xs font-semibold uppercase text-slate-500 dark:text-slate-400 mb-1">${t('debts.schedule')}</div>
                    ${debt.forma_retorn === 'QUOTES'
                        ? `<p class="text-xs text-slate-500 dark:text-slate-400 mb-1">${t('debts.schedule-hint')}</p>`
                        : ''}
                    <div class="max-h-96 overflow-y-auto divide-y divide-slate-100 dark:divide-slate-700/50">
                        ${schedule.map(receipt => renderReceipt(debt, receipt)).join('')}
                    </div>
                </div>` : ''}
            <div>
                <div class="text-xs font-semibold uppercase text-slate-500 dark:text-slate-400 mb-1">${t('debts.linked')}</div>
                ${movements.length === 0
                    ? `<p class="text-sm text-slate-500 dark:text-slate-400">${t('debts.linked-empty')}</p>`
                    : `<div class="divide-y divide-slate-100 dark:divide-slate-700/50">
                           ${movements.map(movement => renderMovement(movement, debt)).join('')}
                       </div>`}
            </div>
        </div>
    `;
}

function renderMovement(movement, debt) {
    const isIncome = movement.type === 'INCOME';
    // A sota i no al costat: la descripció es retalla i se l'enduria.
    const receipt = movement.rebut && debt.forma_retorn === 'QUOTES'
        ? `<span class="block text-xs" title="${t(movement.rebut_triat ? 'debts.receipt-chosen-title' : 'debts.receipt-due-title')}">
               ${escapeHtml(t(movement.rebut_triat ? 'debts.movement-receipt-chosen' : 'debts.movement-receipt',
                   { of: ofReceipt(receiptLabel(movement.rebut, debt.frequencia)) }))}
           </span>`
        : '';
    return `
        <div class="flex gap-2 py-1 text-sm">
            <span class="shrink-0 w-24">${escapeHtml(formatDate(movement.data))}</span>
            <span class="flex-1 min-w-0 text-slate-500 dark:text-slate-400">
                <span class="block truncate">
                    ${escapeHtml(movement.descripcio_curta || movement.empresa || '')}
                    ${movement.es_part
                        ? `<span class="text-xs" title="${t('debts.part-title')}">${t('debts.part')}</span>`
                        : ''}
                </span>
                ${receipt}
            </span>
            <span class="shrink-0 font-medium ${isIncome ? 'text-green-700' : 'text-red-600'}">
                ${isIncome ? '+' : '−'}${formatCurrency(movement.cost)}
            </span>
        </div>
    `;
}

async function handleListClick(event) {
    const button = event.target.closest('button[data-action]');
    if (!button) return;

    const id = Number.parseInt(button.dataset.id, 10);
    if (!Number.isInteger(id)) return;
    const debt = debts.find(candidate => candidate.id === id);

    if (button.dataset.action === 'toggle') {
        if (expandedDebts.has(id)) expandedDebts.delete(id);
        else expandedDebts.add(id);
        render();
        return;
    }

    if (button.dataset.action === 'edit' && debt) {
        openModal(debt);
        return;
    }

    if (button.dataset.action === 'settle' && debt) {
        if (!confirm(t('debts.mark-paid-confirm', { name: debt.nom, amount: formatCurrency(debt.pendent) }))) return;
        await runAndReload(button, () => settleDebtManually(id), 'debts.settle-failed');
        return;
    }

    if (button.dataset.action === 'undo-settle') {
        await runAndReload(button, () => undoDebtManualSettlement(id), 'debts.undo-settle-failed');
        return;
    }

    if (button.dataset.action === 'remove-receipt' && debt) {
        openReceiptModal(debt, button.dataset.date);
        return;
    }

    if (button.dataset.action === 'restore-receipt') {
        button.disabled = true;
        try {
            await restoreDebtReceipt(id, button.dataset.date);
            await loadDebts();
        } catch (error) {
            alert(error.message || t('debts.restore-failed'));
            button.disabled = false;
        }
        return;
    }

    if (button.dataset.action === 'delete') {
        if (!confirm(t('debts.delete-confirm'))) return;
        // La part que em deuen d'un pagament meu no compta com a despesa.
        // Sense deute, aquells diners no sortirien enlloc.
        const hasUncounted = debt?.direccio === 'EM_DEUEN' && (debt.moviments || [])
            .some(movement => movement.type === 'EXPENSE' && movement.exclos_pressupost);
        const countAgain = hasUncounted && confirm(t('debts.count-again-confirm'));
        button.disabled = true;
        try {
            await deleteDebt(id, countAgain);
            expandedDebts.delete(id);
            await loadDebts();
        } catch (error) {
            alert(error.message || t('debts.delete-failed'));
            button.disabled = false;
        }
    }
}

async function runAndReload(button, action, failureKey) {
    button.disabled = true;
    try {
        await action();
        await loadDebts();
    } catch (error) {
        alert(error.message || t(failureKey));
        button.disabled = false;
    }
}

// ============ TREURE UN REBUT ============

/**
 * Pregunta com es treu un rebut: saltar-lo (el que es deu passa al final) o
 * descomptar-lo del deute (una rebaixa).
 */
function openReceiptModal(debt, date) {
    const receipt = (debt.calendari || []).find(candidate => candidate.data === date);
    if (!receipt) return;
    const frequency = debt.frequencia;
    const label = ofReceipt(receiptLabel(date, frequency));
    const period = t(THAT_PERIOD[frequency] || THAT_PERIOD.MENSUAL);

    pendingRemoval = { id: debt.id, date };
    document.getElementById('receipt-modal-title').textContent = t('debts.remove-receipt', { of: label });
    document.getElementById('receipt-modal-hint').textContent = receipt.estat === 'PAGAT' || Number.parseFloat(receipt.pagat) > 0
        ? t('debts.removal-moves-payments')
        : t('debts.removal-summary', { name: debt.nom, amount: formatCurrency(receipt.import) });
    document.getElementById('receipt-skip-hint').textContent = t('debts.skip-hint', { period });
    document.getElementById('receipt-discount-hint').textContent =
        t('debts.discount-hint', { amount: formatCurrency(receipt.import) });
    document.getElementById('receipt-modal-error').classList.add('hidden');

    const modal = document.getElementById('receipt-modal');
    modal.classList.remove('hidden');
    modal.classList.add('flex');
}

function closeReceiptModal() {
    pendingRemoval = null;
    const modal = document.getElementById('receipt-modal');
    modal.classList.add('hidden');
    modal.classList.remove('flex');
}

async function removeReceipt(discount, button) {
    if (!pendingRemoval) return;
    const error = document.getElementById('receipt-modal-error');
    error.classList.add('hidden');
    button.disabled = true;
    try {
        await removeDebtReceipt(pendingRemoval.id, pendingRemoval.date, discount);
        closeReceiptModal();
        await loadDebts();
    } catch (failure) {
        error.textContent = failure.message || t('debts.remove-failed');
        error.classList.remove('hidden');
    } finally {
        button.disabled = false;
    }
}

// ============ FORMULARI ============

function openModal(debt = null) {
    const form = document.getElementById('debt-form');
    form.reset();
    document.getElementById('debt-form-error').classList.add('hidden');
    document.getElementById('debt-modal-title').textContent = t(debt ? 'debts.edit-title' : 'debts.add');

    document.getElementById('debt-id').value = debt?.id || '';
    document.getElementById('debt-direction').value = debt?.direccio || 'DEC';
    document.getElementById('debt-name').value = debt?.nom || '';
    document.getElementById('debt-person').value = debt?.persona?.nom || '';
    document.getElementById('debt-amount').value = debt ? Number.parseFloat(debt.import) : '';
    document.getElementById('debt-date').value = debt?.data || todayInputValue();
    document.getElementById('debt-plan').value = debt?.forma_retorn || 'LLIURE';
    document.getElementById('debt-single-date').value =
        debt?.forma_retorn === 'UNIC' ? debt.data_primer_pagament : '';
    document.getElementById('debt-installment').value =
        debt?.forma_retorn === 'QUOTES' ? Number.parseFloat(debt.quota) : '';
    document.getElementById('debt-frequency').value = debt?.frequencia || 'MENSUAL';
    document.getElementById('debt-first-date').value =
        debt?.forma_retorn === 'QUOTES' ? debt.data_primer_pagament : '';
    document.getElementById('debt-notes').value = debt?.notes || '';

    // Un deute nou que dec es reserva per defecte a "Pagament de deutes":
    // és on anirà la devolució, i sense reserva el pressupost donaria per
    // lliures uns diners que ja estan compromesos.
    const defaultLeaf = leafCategories(categories).find(category => category.nom === DEFAULT_REPAYMENT_LEAF);
    const categoryId = debt ? debt.category?.id : defaultLeaf?.id;
    document.getElementById('debt-category').value = categoryId ? String(categoryId) : '-1';

    refreshPlanFields();

    const modal = document.getElementById('debt-modal');
    modal.classList.remove('hidden');
    modal.classList.add('flex');
}

function closeModal() {
    const modal = document.getElementById('debt-modal');
    modal.classList.add('hidden');
    modal.classList.remove('flex');
}

/** Ensenya els camps de la forma de retorn triada i el calendari que en sortirà. */
function refreshPlanFields() {
    const plan = document.getElementById('debt-plan').value;
    const direction = document.getElementById('debt-direction').value;

    document.getElementById('debt-single-fields').classList.toggle('hidden', plan !== 'UNIC');
    document.getElementById('debt-installment-fields').classList.toggle('hidden', plan !== 'QUOTES');
    // Només es reserva el que dec, i només si hi ha calendari: sense dates no
    // se sap a quin mes toca.
    document.getElementById('debt-category-field').classList.toggle('hidden', direction !== 'DEC' || plan === 'LLIURE');

    const preview = document.getElementById('debt-plan-preview');
    const text = plan === 'QUOTES' ? previewInstallments() : '';
    preview.textContent = text;
    preview.classList.toggle('hidden', !text);
}

/**
 * "10 pagaments; l'últim, de 100 €, el 05/07/2027".
 *
 * És el mateix càlcul que fa el backend, repetit aquí només per ensenyar-lo
 * abans de desar: el calendari de debò és el que torna el servidor.
 */
function previewInstallments() {
    const amount = Number.parseFloat(document.getElementById('debt-amount').value);
    const installment = Number.parseFloat(document.getElementById('debt-installment').value);
    const firstDate = document.getElementById('debt-first-date').value;
    if (!(amount > 0) || !(installment > 0) || !firstDate) return '';

    const count = Math.ceil(amount / installment - 1e-9);
    if (count > 600) return t('debts.too-many');
    const last = Math.round((amount - installment * (count - 1)) * 100) / 100;
    const frequency = FREQUENCIES[document.getElementById('debt-frequency').value] || FREQUENCIES.MENSUAL;
    const lastDate = addPeriods(firstDate, frequency, count - 1);

    return count === 1
        ? t('debts.preview-single', { date: formatDate(lastDate) })
        : t('debts.preview-many', { count, amount: formatCurrency(last), date: formatDate(lastDate) });
}

/**
 * Suma períodes a una data "AAAA-MM-DD" com ho fa el backend.
 *
 * Els mesos es compten des del primer pagament i el dia es retalla a l'últim
 * del mes: a JavaScript, el 31 de gener més un mes dona el 3 de març.
 */
function addPeriods(isoDate, frequency, periods) {
    const [year, month, day] = isoDate.split('-').map(Number);
    if (frequency.setmanes) {
        const date = new Date(year, month - 1, day + 7 * periods);
        return toIsoDate(date);
    }
    const targetMonth = new Date(year, month - 1 + frequency.mesos * periods, 1);
    const lastDay = new Date(targetMonth.getFullYear(), targetMonth.getMonth() + 1, 0).getDate();
    targetMonth.setDate(Math.min(day, lastDay));
    return toIsoDate(targetMonth);
}

async function handleSubmit(event) {
    event.preventDefault();
    const error = document.getElementById('debt-form-error');
    error.classList.add('hidden');

    const id = document.getElementById('debt-id').value;
    const direction = document.getElementById('debt-direction').value;
    const plan = document.getElementById('debt-plan').value;

    // Els noms han de coincidir amb els @JsonProperty de Debt.
    const payload = {
        nom: document.getElementById('debt-name').value.trim(),
        direccio: direction,
        import: Number.parseFloat(document.getElementById('debt-amount').value),
        data: document.getElementById('debt-date').value,
        forma_retorn: plan,
        notes: document.getElementById('debt-notes').value.trim(),
        // -1 vol dir "sense categoria": en una actualització parcial, no
        // enviar-la la deixaria com estava.
        category: { id: -1 }
    };
    if (plan === 'UNIC') {
        payload.data_primer_pagament = document.getElementById('debt-single-date').value || null;
    }
    if (plan === 'QUOTES') {
        payload.quota = Number.parseFloat(document.getElementById('debt-installment').value) || null;
        payload.frequencia = document.getElementById('debt-frequency').value;
        payload.data_primer_pagament = document.getElementById('debt-first-date').value || null;
    }
    // Pel nom: el backend la busca o la crea. En editar, buidar-lo la treu.
    const personName = document.getElementById('debt-person').value.trim();
    if (personName) payload.persona = { nom: personName };
    else if (id) payload.persona = { id: -1 };
    const categoryId = Number.parseInt(document.getElementById('debt-category').value, 10);
    if (direction === 'DEC' && plan !== 'LLIURE' && categoryId > 0) {
        payload.category = { id: categoryId };
    }

    const submitButton = event.target.querySelector('button[type="submit"]');
    submitButton.disabled = true;
    try {
        if (id) {
            await updateDebt(Number.parseInt(id, 10), payload);
        } else {
            await createDebt(payload);
        }
        closeModal();
        await loadDebts();
    } catch (failure) {
        error.textContent = failure.message || t('debts.save-failed');
        error.classList.remove('hidden');
    } finally {
        submitButton.disabled = false;
    }
}

// ============ DATES ============

function toIsoDate(date) {
    const month = String(date.getMonth() + 1).padStart(2, '0');
    const day = String(date.getDate()).padStart(2, '0');
    return `${date.getFullYear()}-${month}-${day}`;
}

/** Avui com a "AAAA-MM-DD". toISOString() passaria a UTC i podria restar un dia. */
function todayInputValue() {
    return toIsoDate(new Date());
}

