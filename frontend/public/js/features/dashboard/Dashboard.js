import { getTransactions, getOverallSummary, getBankConnections, formatCurrency, escapeHtml } from '../../api.js';
import { t, formatDate, formatList, formatPercent } from '../../i18n.js';
import { bankWarnings } from '../../bankReturn.js';

/**
 * El tauler: el resum de tot el que hi ha i els últims moviments.
 *
 * Les xifres les calcula el backend (GET /analytics/overall) amb el mateix
 * criteri que l'anàlisi i el pressupost. Abans es calculaven aquí, amb un
 * criteri propi que no sabia què era l'estalvi: els 300 € passats a Estalvis
 * sortien com a despesa al tauler i com a estalvi al pressupost.
 */

export async function initDashboard(container) {
    container.innerHTML = `
        <div id="bank-notice" class="card mb-4 hidden"></div>
        <div class="dashboard-grid">
            <div class="card stat-card">
                <span class="stat-icon stat-icon-income material-symbols-outlined" aria-hidden="true">arrow_downward</span>
                <h3 class="card-title">${t('dashboard.income')}</h3>
                <div class="stat-value text-success" id="total-ingressos">${formatCurrency(0)}</div>
                <div class="stat-label">${t('dashboard.income-hint')}</div>
            </div>
            <div class="card stat-card">
                <span class="stat-icon stat-icon-expense material-symbols-outlined" aria-hidden="true">arrow_upward</span>
                <h3 class="card-title">${t('dashboard.expenses')}</h3>
                <div class="stat-value text-error" id="total-despeses">${formatCurrency(0)}</div>
                <div class="stat-label">${t('dashboard.expenses-hint')}</div>
            </div>
            <div class="card stat-card">
                <span class="stat-icon stat-icon-savings material-symbols-outlined" aria-hidden="true">savings</span>
                <h3 class="card-title">${t('dashboard.saved')}</h3>
                <div class="stat-value text-teal-700 dark:text-teal-400" id="total-estalviat">${formatCurrency(0)}</div>
                <div class="stat-label" id="taxa-estalvi">${t('dashboard.saved-hint')}</div>
            </div>
            <div class="card stat-card">
                <span class="stat-icon stat-icon-balance material-symbols-outlined" aria-hidden="true">balance</span>
                <h3 class="card-title">${t('dashboard.unassigned')}</h3>
                <div class="stat-value" id="sense-destinar">${formatCurrency(0)}</div>
                <div class="stat-label">${t('dashboard.unassigned-hint')}</div>
            </div>
        </div>

        <div class="grid grid-cols-1 lg:grid-cols-2 gap-4">
            <div class="card">
                <div class="card-header">
                    <h3 class="card-title">${t('dashboard.top-categories')}</h3>
                    <a class="btn btn-sm btn-outline" href="#analytics" data-view="analytics">${t('dashboard.see-analysis')}</a>
                </div>
                <div id="top-categories-list" class="space-y-4">
                    <div class="text-center text-sm text-gray-500">${t('common.loading')}</div>
                </div>
            </div>

            <div class="card">
                <div class="card-header">
                    <h3 class="card-title">${t('dashboard.recent')}</h3>
                    <a class="btn btn-sm btn-outline" href="#transactions" data-view="transactions">${t('dashboard.see-all')}</a>
                </div>
                <div class="table-responsive">
                    <table class="table recent-table">
                        <thead>
                            <tr>
                                <th>${t('table.date')}</th>
                                <th>${t('table.company')}</th>
                                <th class="text-right">${t('table.amount')}</th>
                            </tr>
                        </thead>
                        <tbody id="recent-transactions">
                            <tr><td colspan="3" class="text-center">${t('common.loading')}</td></tr>
                        </tbody>
                    </table>
                </div>
            </div>
        </div>
    `;

    try {
        const [summary, transactions] = await Promise.all([getOverallSummary(), getTransactions()]);
        updateStats(summary);
        renderRecentTransactions(transactions);
        renderTopCategories(summary.top_categories || []);
        await renderBankNotice(container.querySelector('#bank-notice'));
    } catch (error) {
        console.error('Error loading dashboard:', error);
        container.innerHTML += `<div class="alert alert-error mt-4">${escapeHtml(t('dashboard.load-failed', { message: error.message }))}</div>`;
    }
}

/**
 * El que ha arribat dels bancs i espera una decisió, i els permisos caducats:
 * sense dir-ho aquí, els moviments deixarien d'arribar sense que es notés.
 */
async function renderBankNotice(notice) {
    let warnings;
    try {
        warnings = bankWarnings((await getBankConnections()).connexions);
    } catch (error) {
        // El tauler ja s'ha pintat: això només és un avís.
        console.warn('Bancs connectats:', error.message);
        return;
    }
    const lines = [
        ...(warnings.pending > 0 ? [t('banks.pending', { count: warnings.pending })] : []),
        ...(warnings.expired.length > 0 ? [t('banks.expired-banks', { banks: formatList(warnings.expired) })] : [])
    ];
    if (lines.length === 0) return;
    notice.innerHTML = `
        <div class="flex flex-wrap items-center justify-between gap-3">
            <p class="text-sm">${escapeHtml(lines.join(' '))}</p>
            <a class="btn btn-sm btn-primary" href="#upload" data-view="upload">${t('banks.see')}</a>
        </div>`;
    notice.classList.remove('hidden');
}

/**
 * Despeses inclou el que s'ha pagat des d'un compte d'estalvi (un regal amb
 * la targeta de Trade Republic), però «Sense destinar» no ho resta: surt del
 * que ja s'havia apartat.
 */
function updateStats(summary) {
    const income = Number(summary.total_income) || 0;
    const expense = Number(summary.total_expense) || 0;
    const saved = Number(summary.total_savings) || 0;
    const unassigned = Number(summary.unassigned) || 0;

    document.getElementById('total-ingressos').textContent = formatCurrency(income);
    document.getElementById('total-despeses').textContent = formatCurrency(expense);
    document.getElementById('total-estalviat').textContent = formatCurrency(saved);
    if (summary.savings_rate != null) {
        document.getElementById('taxa-estalvi').textContent =
            t('dashboard.savings-rate', { rate: formatPercent(summary.savings_rate) });
    }

    const unassignedElement = document.getElementById('sense-destinar');
    unassignedElement.textContent = formatCurrency(unassigned);
    unassignedElement.classList.toggle('text-success', unassigned >= 0);
    unassignedElement.classList.toggle('text-error', unassigned < 0);
}

/** Les que dona el backend, ja ordenades: d'un moviment dividit, cada part a la seva. */
function renderTopCategories(topCategories) {
    const sortedCategories = topCategories.map(item => [item.category, Number(item.total) || 0]);

    const container = document.getElementById('top-categories-list');
    
    if (sortedCategories.length === 0) {
        container.innerHTML = `<div class="text-center text-sm text-gray-500">${t('dashboard.no-expenses')}</div>`;
        return;
    }

    const maxValue = sortedCategories[0][1];

    container.innerHTML = sortedCategories.map(([name, value]) => `
        <div>
            <div class="flex items-center justify-between gap-3 text-sm mb-1.5">
                <span class="font-medium text-gray-700">${escapeHtml(name)}</span>
                <span class="font-semibold text-gray-900">${formatCurrency(value)}</span>
            </div>
            <div class="w-full bg-gray-200 rounded-full h-2">
                <div class="bg-primary h-2 rounded-full" style="width: ${(value / maxValue) * 100}%"></div>
            </div>
        </div>
    `).join('');
}

function renderRecentTransactions(transactions) {
    const tbody = document.getElementById('recent-transactions');
    const recent = transactions.slice(0, 5);

    if (recent.length === 0) {
        tbody.innerHTML = `<tr><td colspan="3" class="text-center">${t('dashboard.no-recent')}</td></tr>`;
        return;
    }

    tbody.innerHTML = recent.map(transaction => {
        const isIncome = transaction.type === 'INCOME';
        const amountClass = isIncome ? 'text-success' : 'text-error';
        const sign = isIncome ? '+' : '-';
        
        return `
        <tr>
            <td class="text-sm text-gray-500">${formatDate(transaction.data)}</td>
            <td class="font-medium text-gray-900">${escapeHtml(transaction.empresa || t('common.unknown'))}</td>
            <td class="text-right font-bold ${amountClass}">${sign}${formatCurrency(parseFloat(transaction.cost))}</td>
        </tr>
    `}).join('');
}
