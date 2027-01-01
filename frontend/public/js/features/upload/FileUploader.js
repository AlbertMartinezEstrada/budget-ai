import {
    uploadCsv, confirmTransactions, getCategories, getAccounts, getDebts, getPeople,
    getImportRules, createImportRule, deleteImportRule, closeBankReview, formatCurrency, escapeHtml
} from '../../api.js';
import { categoryOptions, leafCategories } from '../../categoryOptions.js';
import { counterpartOptions, transferCounts } from '../../transfers.js';
import { setUpSplitEditor } from '../transactions/SplitEditor.js';
import { setUpSharedExpenseEditor, setUpRepaymentPicker } from '../transactions/SharedExpenseEditor.js';
import { canShare, repaymentCandidates, openSharedExpenseDebts } from '../../sharedExpense.js';
import { setUpDebtLinkPicker } from './DebtLinkPicker.js';
import { debtDisplayName, suggestedDebtCategory } from '../../debtLinks.js';
import { receiptLabel } from '../../debtReceipts.js';
import { t, formatDate, formatList } from '../../i18n.js';
import { submitOnce } from '../../submitOnce.js';
import { setUpBankConnections } from './BankConnections.js';

/** On va el que ningú ha classificat (Category.UNCATEGORIZED). */
const UNCATEGORIZED = 'Altres';

/**
 * Ingrés o despesa.
 *
 * L'import es desa sempre en positiu i el signe viu només al tipus, així que
 * sense ensenyar-lo un ingrés de 2.000 € i una despesa de 2.000 € es veien
 * exactament igual a la revisió. I no és un detall estètic: el tipus decideix
 * si el saldo del compte puja o baixa en confirmar.
 */
const TYPES = {
    EXPENSE: { etiqueta: 'common.expense', signe: '−', classe: 'text-error' },
    INCOME:  { etiqueta: 'common.income',  signe: '+', classe: 'text-success' }
};

const typeOf = (transaction) => TYPES[transaction.type] ? transaction.type : 'EXPENSE';

export async function initUpload(container) {
    container.innerHTML = `
        <div id="bank-connections"></div>

        <div class="card mb-4">
            <div class="card-header">
                <h3 class="card-title">${t('upload.title')}</h3>
                <span class="material-symbols-outlined" style="font-size: 1.5rem; color: var(--accent-text);">cloud_upload</span>
            </div>
            <div class="upload-area" id="drop-zone">
                <input type="file" id="file-input" accept=".csv" class="file-input">
                <label for="file-input" class="file-label">
                    <span class="material-symbols-outlined" style="font-size: 3rem; color: var(--text-secondary);">csv</span>
                    <span class="mt-2 text-sm text-gray-600 dark:text-slate-300">${t('upload.drop')}</span>
                </label>
                <button id="upload-btn" class="btn btn-primary mt-4" disabled>${t('upload.analyse')}</button>
            </div>
            <div class="form-group mt-3">
                <label for="upload-account">${t('upload.account')}</label>
                <select id="upload-account" class="form-control"></select>
                <p class="text-sm text-muted mt-1">${t('upload.account-hint')}</p>
            </div>
            <div id="upload-status" class="mt-4 text-center hidden"></div>
        </div>

        <details class="card mb-4">
            <summary style="cursor: pointer; padding: 1rem; font-weight: 600;">${t('upload.rules')}</summary>
            <div class="p-3">
                <p class="text-sm text-muted mb-3">${t('upload.rules-hint')}</p>
                <form id="rule-form" class="flex flex-wrap items-end gap-2 mb-3">
                    <div class="form-group" style="flex: 1; min-width: 12rem; margin: 0;">
                        <label for="rule-pattern">${t('upload.rule-pattern')}</label>
                        <input type="text" id="rule-pattern" maxlength="255" class="form-control"
                               placeholder="${t('upload.rule-pattern-placeholder')}" required>
                    </div>
                    <div class="form-group" style="min-width: 12rem; margin: 0;">
                        <label for="rule-transfer">${t('upload.rule-transfer')}</label>
                        <select id="rule-transfer" class="form-control"></select>
                    </div>
                    <div class="form-group" style="min-width: 12rem; margin: 0;">
                        <label for="rule-category">${t('upload.rule-category')}</label>
                        <select id="rule-category" class="form-control"></select>
                    </div>
                    <button type="submit" class="btn btn-primary">${t('upload.add-rule')}</button>
                </form>
                <div id="rules-list"></div>
            </div>
        </details>

        <div id="review-section" class="card hidden">
            <div class="card-header bg-warning-light">
                <h3 class="card-title text-warning-dark">${t('upload.review-title')}</h3>
                <div class="flex gap-2">
                    <button id="cancel-review" class="btn btn-outline btn-sm">${t('common.cancel')}</button>
                    <button id="confirm-review" class="btn btn-success btn-sm">${t('upload.confirm')}</button>
                </div>
            </div>

            <div class="flex flex-wrap items-center justify-between gap-3 p-3">
                <input type="search" id="review-search" class="input input-sm"
                       style="min-width: 16rem;"
                       placeholder="${t('upload.search-placeholder')}">
                <div class="flex items-center gap-2">
                    <button id="select-all" class="btn btn-outline btn-sm" type="button">${t('upload.select-all')}</button>
                    <button id="select-none" class="btn btn-outline btn-sm" type="button">${t('upload.select-none')}</button>
                </div>
            </div>
            <label id="review-doubts-option" class="flex items-center gap-2 px-3 pb-2 text-sm hidden">
                <input type="checkbox" id="review-doubts">
                <span id="review-doubts-label"></span>
            </label>
            <p id="review-bank-hint" class="px-3 pb-2 text-sm text-muted hidden">${t('banks.review-hint')}</p>
            <p id="review-summary" class="px-3 pb-2 text-sm text-gray-500"></p>

            <div class="table-responsive max-h-96 overflow-y-auto">
                <table class="table table-sm">
                    <thead>
                        <tr>
                            <th style="width: 2.5rem;"></th>
                            <th>${t('table.date')}</th>
                            <th>${t('common.type')}</th>
                            <th>${t('upload.company-editable')}</th>
                            <th>${t('upload.category-select')}</th>
                            <th class="text-right">${t('table.amount')}</th>
                            <th title="${t('upload.excluded-title')}">${t('transactions.excluded')}</th>
                            <th style="width: 3rem;"></th>
                        </tr>
                    </thead>
                    <tbody id="review-body"></tbody>
                </table>
            </div>
            <p id="review-empty" class="p-4 text-center text-gray-500 hidden">${t('upload.no-match')}</p>
        </div>
    `;

    const dropZone = document.getElementById('drop-zone');
    const fileInput = document.getElementById('file-input');
    const uploadButton = document.getElementById('upload-btn');
    const statusDiv = document.getElementById('upload-status');
    const reviewSection = document.getElementById('review-section');
    const reviewBody = document.getElementById('review-body');
    const confirmButton = document.getElementById('confirm-review');
    const cancelButton = document.getElementById('cancel-review');

    let currentReviewData = [];
    // Si es revisen línies d'un banc connectat: de quin compte del banc i fins a quina.
    let bankReview = null;
    // Les files que cal mirar; la resta està clara i d'entrada no s'ensenya.
    let rowsToLook = new Set();
    let categoriesList = [];
    let debts = [];

    // Load categories immediately
    try {
        categoriesList = await getCategories();
    } catch (error) {
        console.error('Error loading categories:', error);
    }

    // Per vincular una part d'un moviment a un deute. Sense deutes la revisió
    // funciona igual: només no se'n poden triar.
    try {
        debts = await getDebts();
    } catch (error) {
        console.error('Error loading debts:', error);
    }
    const debtsById = new Map(debts.map(debt => [debt.id, debt]));
    // Per triar-les en compartir un pagament; les noves les crea el backend en importar.
    let people = [];
    async function reloadPeople() {
        try {
            people = await getPeople();
        } catch (error) {
            console.error('Error loading people:', error);
        }
    }
    await reloadPeople();
    // Després d'importar, els deutes nous (les despeses compartides que s'hi
    // han agrupat) han de poder rebre els Bizums del pròxim extracte.
    async function reloadDebts() {
        try {
            debts = await getDebts();
            debtsById.clear();
            debts.forEach(debt => debtsById.set(debt.id, debt));
        } catch (error) {
            console.error('Error loading debts:', error);
        }
        await reloadPeople();
    }
    const leaves = leafCategories(categoriesList);
    const leafNameById = new Map(leaves.map(category => [category.id, category.nom]));
    const leafNames = new Set(leaves.map(category => category.nom));

    // Dividir un moviment abans d'importar-lo: les parts es guarden a la fila
    // i s'envien amb la confirmació. El backend les valida abans de moure cap
    // saldo, i si alguna no quadra no s'importa res.
    const openSplitter = setUpSplitEditor(container, {
        categories: categoriesList,
        debts,
        save: async (transaction, parts) => {
            transaction.parts = parts;
            // Dividit, el deute és de cada part: el de la fila sencera ja no mana.
            if (!transaction.torna_compartida) {
                delete transaction.deute_id;
                delete transaction.deute_rebut;
            }
            renderReviewTable();
        },
        remove: async (transaction) => {
            delete transaction.parts;
            renderReviewTable();
        }
    });
    const isSplit = (transaction) => (transaction.parts || []).length > 0;

    // ============ DESPESA COMPARTIDA ============
    // El sopar de 40 € entre quatre i els Bizums que el tornen, agrupats abans
    // d'importar. La fila del pagament porta despesa_compartida, la dels
    // Bizums cobrament_de amb la mateixa clau, i el backend ho aplica a la
    // mateixa confirmació: si alguna cosa no quadra, no s'importa res. Un Bizum
    // que torna una despesa compartida d'abans va al seu deute (deute_id).
    const isShared = (transaction) => Boolean(transaction.despesa_compartida);
    const sharedPayment = (key) => currentReviewData.find(row => row.despesa_compartida?.clau === key);
    // torna_compartida és de la pantalla: distingeix el Bizum que torna una
    // despesa compartida d'abans (no compta, i no es pot desmarcar) d'una fila
    // vinculada a un deute qualsevol, on el «no compta» el decideix l'usuari.
    const repaysSomething = (transaction) => Boolean(transaction.cobrament_de) || Boolean(transaction.torna_compartida);
    const isRepayable = (transaction) => typeOf(transaction) === 'INCOME' && !isSplit(transaction)
        && !(Number(transaction.compte_contrapart_id) > 0);
    const sharedExpenseDebts = () => openSharedExpenseDebts(debts);

    /** Treu el Bizum de la despesa compartida o del deute que tornava: torna a comptar. */
    function unlinkRepayment(row) {
        delete row.cobrament_de;
        delete row.cobrament_deutor;
        delete row.torna_compartida;
        delete row.deute_id;
        delete row.deute_rebut;
        row.exclos_pressupost = false;
    }

    /** Desfà l'agrupació d'un pagament i deixa lliures els seus Bizums. */
    function unshare(payment) {
        const key = payment.despesa_compartida?.clau;
        currentReviewData.filter(row => key && row.cobrament_de === key).forEach(unlinkRepayment);
        delete payment.despesa_compartida;
    }

    const openSharer = setUpSharedExpenseEditor(container, {
        save: async (payment, { nom, deutors }) => {
            const key = payment.despesa_compartida?.clau || `fila-${currentReviewData.indexOf(payment)}`;
            currentReviewData.filter(row => row.cobrament_de === key).forEach(unlinkRepayment);
            // Cada persona pel nom: en importar, el backend la busca o la crea.
            payment.despesa_compartida = {
                clau: key,
                nom,
                deutors: deutors.map(debtor => ({ persona: { nom: debtor.nom }, import: debtor.import }))
            };
            payment.inclos = true;
            // Els Bizums triats s'importen, vinculats a la persona que els envia i sense comptar.
            deutors.forEach((debtor, debtorIndex) => {
                debtor.cobraments.map(index => currentReviewData[Number.parseInt(index, 10)]).filter(Boolean).forEach(row => {
                    row.cobrament_de = key;
                    row.cobrament_deutor = debtorIndex;
                    row.exclos_pressupost = true;
                    row.inclos = true;
                });
            });
            renderReviewTable();
        },
        remove: async (payment) => {
            unshare(payment);
            renderReviewTable();
        }
    });

    function openShare(index) {
        const payment = currentReviewData[index];
        const key = payment.despesa_compartida?.clau;
        // Els ingressos de l'extracte que no tornen cap altra cosa, o ja aquesta.
        const free = currentReviewData.filter(row => isRepayable(row)
            && (row.cobrament_de ? row.cobrament_de === key : !(Number(row.deute_id) > 0)));
        const candidates = repaymentCandidates(payment, free.map(row => ({ ...row, row })))
            .map(candidate => ({
                key: currentReviewData.indexOf(candidate.row),
                data: candidate.data,
                empresa: candidate.empresa,
                cost: candidate.cost
            }));
        const current = payment.despesa_compartida
            ? {
                nom: payment.despesa_compartida.nom,
                deutors: payment.despesa_compartida.deutors.map((debtor, debtorIndex) => ({
                    nom: debtor.persona.nom,
                    import: debtor.import,
                    cobraments: currentReviewData
                        .map((row, rowIndex) => (row.cobrament_de === key && (row.cobrament_deutor ?? 0) === debtorIndex
                            ? rowIndex : null))
                        .filter(rowIndex => rowIndex !== null)
                }))
            }
            : null;
        openSharer(payment, { candidates, people, current });
    }

    const openRepaymentPicker = setUpRepaymentPicker(container, {
        save: async (income, choice) => {
            unlinkRepayment(income);
            const [kind, value, debtorIndex] = String(choice).split(':');
            if (kind === 'grup') {
                income.cobrament_de = value;
                income.cobrament_deutor = Number.parseInt(debtorIndex, 10) || 0;
            } else {
                income.deute_id = Number.parseInt(value, 10);
                income.torna_compartida = true;
            }
            income.exclos_pressupost = true;
            income.inclos = true;
            renderReviewTable();
        },
        remove: async (income) => {
            unlinkRepayment(income);
            renderReviewTable();
        }
    });

    /** On pot anar un Bizum: les despeses compartides d'aquest extracte i els deutes oberts d'abans. */
    function repaymentChoices() {
        return [
            // Una opció per persona de cada despesa compartida de l'extracte.
            ...currentReviewData.filter(isShared).flatMap(payment => payment.despesa_compartida.deutors.map((debtor, index) => ({
                value: `grup:${payment.despesa_compartida.clau}:${index}`,
                label: t('shared.repay-option-new', {
                    name: debtorShareName(payment, index),
                    date: formatDate(payment.data)
                })
            }))),
            ...sharedExpenseDebts().map(debt => ({
                value: `deute:${debt.id}`,
                label: t('shared.repay-option-debt', { name: debtDisplayName(debt), pending: formatCurrency(debt.pendent) })
            }))
        ];
    }

    function openRepayment(index) {
        const income = currentReviewData[index];
        const current = income.cobrament_de ? `grup:${income.cobrament_de}:${income.cobrament_deutor ?? 0}`
            : income.torna_compartida ? `deute:${income.deute_id}` : null;
        openRepaymentPicker(income, { choices: repaymentChoices(), current });
    }

    /** «Joan · Sopar»: la part d'una persona d'una despesa compartida de l'extracte. */
    function debtorShareName(payment, index) {
        const shared = payment.despesa_compartida;
        const expense = shared.nom || payment.empresa || t('common.unknown');
        const person = shared.deutors?.[index]?.persona?.nom;
        return person ? `${person} · ${expense}` : expense;
    }

    /** Sota l'empresa: què és de la despesa compartida aquesta fila. */
    function sharedLine(transaction) {
        if (isShared(transaction)) {
            const shared = transaction.despesa_compartida;
            const owed = shared.deutors.reduce((sum, debtor) => sum + Math.round(Number(debtor.import) * 100), 0) / 100;
            return `<div class="text-sm text-muted mt-1">
                        ${escapeHtml(t('shared.review-payment', {
                            name: shared.nom || transaction.empresa || t('common.unknown'),
                            mine: formatCurrency((Number.parseFloat(transaction.cost) || 0) - owed),
                            people: formatList(shared.deutors.map(debtor => `${debtor.persona.nom} ${formatCurrency(debtor.import)}`))
                        }))}
                    </div>`;
        }
        const payment = transaction.cobrament_de ? sharedPayment(transaction.cobrament_de) : null;
        const repaid = payment
            ? debtorShareName(payment, transaction.cobrament_deutor ?? 0)
            : transaction.torna_compartida ? debtDisplayName(debtsById.get(transaction.deute_id)) : null;
        return repaid
            ? `<div class="text-sm text-muted mt-1">${escapeHtml(t('shared.review-repays', { name: repaid }))}</div>`
            : '';
    }

    // ============ DEUTE ============
    // La quota de la Steam Deck o l'entrada d'un préstec, vinculades ja a la
    // revisió i no editant el moviment després. Com a l'edició: el deute, el
    // rebut que paga si va a quotes, i la categoria que es proposa.
    const isDebtLinked = (transaction) => Number(transaction.deute_id) > 0 && !transaction.torna_compartida
        && !isSplit(transaction);

    const openDebtLinker = setUpDebtLinkPicker(container, {
        save: (row, { debtId, receipt }) => {
            row.deute_id = debtId;
            if (receipt) row.deute_rebut = receipt;
            else delete row.deute_rebut;
            const suggested = suggestedDebtCategory(debtsById.get(debtId), typeOf(row));
            if (suggested && leafNames.has(suggested)) row.categoria = suggested;
            row.inclos = true;
            renderReviewTable();
        },
        remove: (row) => {
            delete row.deute_id;
            delete row.deute_rebut;
            renderReviewTable();
        }
    });

    function openDebtLink(index) {
        const row = currentReviewData[index];
        openDebtLinker(row, {
            debts,
            current: isDebtLinked(row) ? { debtId: row.deute_id, receipt: row.deute_rebut || null } : null
        });
    }

    /** Sota l'empresa: a quin deute va la fila, i quin rebut paga si se n'ha triat un. */
    function debtLine(transaction) {
        if (!isDebtLinked(transaction)) return '';
        const debt = debtsById.get(transaction.deute_id);
        const name = debt?.nom || t('common.unknown');
        const text = transaction.deute_rebut
            ? t('upload.debt-line-receipt', { name, receipt: receiptLabel(transaction.deute_rebut, debt?.frequencia) })
            : t('upload.debt-line', { name });
        return `<div class="text-sm text-muted mt-1">${escapeHtml(text)}</div>`;
    }

    // Un extracte és d'un compte. Sense triar-lo, tot queia al principal i amb
    // tres comptes els saldos i el pressupost deixaven de voler dir res.
    let accounts = [];
    try {
        accounts = await getAccounts();
        document.getElementById('upload-account').innerHTML = accounts
            .map(account => `<option value="${account.id}">${escapeHtml(account.nom)}</option>`)
            .join('');
    } catch (error) {
        console.error('Error loading accounts:', error);
    }
    const accountsById = new Map(accounts.map(account => [account.id, account]));
    const importAccount = () => accountsById.get(Number.parseInt(document.getElementById('upload-account').value, 10));

    // ============ REGLES ============
    const rulesList = document.getElementById('rules-list');

    async function renderRules() {
        try {
            const rules = await getImportRules();
            rulesList.innerHTML = rules.length === 0
                ? `<p class="text-sm text-muted">${t('upload.no-rules')}</p>`
                : rules.map(rule => `
                    <div class="flex items-center justify-between gap-2 py-1 text-sm">
                        <span>
                            <code>${escapeHtml(rule.patro)}</code>
                            ${rule.compte_traspas_id
                                ? escapeHtml(t('upload.rule-to-transfer', {
                                    account: accountsById.get(rule.compte_traspas_id)?.nom || t('transfers.another-account')
                                }))
                                : rule.marca_exclos ? t('upload.rule-excluded') : ''}
                            ${rule.categoria ? `→ ${escapeHtml(rule.categoria)}` : ''}
                        </span>
                        <button class="btn btn-sm btn-outline" data-action="delete-rule"
                                data-id="${rule.id}" type="button">${t('common.delete')}</button>
                    </div>`).join('');
        } catch (error) {
            rulesList.innerHTML = `<p class="text-error text-sm">${escapeHtml(error.message)}</p>`;
        }
    }

    // Només fulles: una regla que assignés un grup faria que el moviment es
    // rebutgés en confirmar.
    const ruleCategorySelect = document.getElementById('rule-category');
    ruleCategorySelect.innerHTML = `<option value="">${t('upload.rule-keep-category')}</option>`
        + categoryOptions(categoriesList, { value: (category) => category.nom });

    // Qualsevol compte: la regla s'aplica a tots els extractes, i al del
    // mateix compte el backend no la fa servir.
    const ruleTransferSelect = document.getElementById('rule-transfer');
    ruleTransferSelect.innerHTML = counterpartOptions(accounts, null, null, t('upload.rule-not-transfer'));

    document.getElementById('rule-form').addEventListener('submit', submitOnce(async (event) => {
        event.preventDefault();
        const patro = document.getElementById('rule-pattern').value.trim();
        if (!patro) return;

        try {
            const transferAccountId = Number.parseInt(ruleTransferSelect.value, 10);
            await createImportRule({
                patro,
                // Un traspàs no es marca: si compta, ho decideixen els comptes.
                marca_exclos: !Number.isInteger(transferAccountId),
                categoria: ruleCategorySelect.value || null,
                ...(Number.isInteger(transferAccountId) ? { compte_traspas_id: transferAccountId } : {})
            });
            document.getElementById('rule-pattern').value = '';
            ruleTransferSelect.value = '';
            await renderRules();
        } catch (error) {
            alert(error.message || t('upload.rule-save-failed'));
        }
    }));

    rulesList.addEventListener('click', async (event) => {
        const button = event.target.closest('button[data-action="delete-rule"]');
        if (!button) return;

        try {
            await deleteImportRule(Number.parseInt(button.dataset.id, 10));
            await renderRules();
        } catch (error) {
            alert(error.message || t('upload.rule-delete-failed'));
        }
    });

    await renderRules();

    fileInput.addEventListener('change', () => {
        if (fileInput.files.length > 0) {
            uploadButton.disabled = false;
            statusDiv.textContent = t('upload.file-selected', { name: fileInput.files[0].name });
            statusDiv.classList.remove('hidden');
        } else {
            uploadButton.disabled = true;
            statusDiv.classList.add('hidden');
        }
    });

    /**
     * Si cal que algú miri la fila: la IA dubta, no té categoria o surt desmarcada
     * per un motiu. L'altra pota d'un traspàs ja desat s'explica sola.
     */
    const needsLook = (transaction) => !transaction.traspas_registrat && Boolean(transaction.categoria_dubtosa
        || transaction.possible_repetit || transaction.moneda_extracte
        || !leafNames.has(transaction.categoria) || transaction.categoria === UNCATEGORIZED);

    /** @param bank el compte del banc i l'última línia, si no ve d'un fitxer */
    function openReview(data, bank = null) {
        bankReview = bank;
        currentReviewData = data.map(transaction => ({
            ...transaction,
            inclos: !transaction.traspas_registrat && !transaction.possible_repetit
                && !transaction.moneda_extracte
        }));
        // Es decideix en obrir: una fila que es corregeix no ha de desaparèixer mentre s'hi treballa.
        rowsToLook = new Set(currentReviewData.filter(needsLook));
        const clear = currentReviewData.length - rowsToLook.size;
        document.getElementById('review-doubts-option').classList.toggle('hidden', clear === 0);
        document.getElementById('review-doubts').checked = clear > 0;
        document.getElementById('review-doubts-label').textContent = t('upload.only-doubts',
            { count: clear, doubts: rowsToLook.size });
        // Les línies d'un banc ja tenen el seu compte.
        document.getElementById('upload-account').disabled = bank !== null;
        document.getElementById('review-bank-hint').classList.toggle('hidden', bank === null);
        document.getElementById('review-search').value = '';
        renderReviewTable();
        reviewSection.classList.remove('hidden');
    }

    function closeReview() {
        reviewSection.classList.add('hidden');
        currentReviewData = [];
        bankReview = null;
        reviewBody.innerHTML = '';
        document.getElementById('upload-account').disabled = false;
        document.getElementById('review-search').value = '';
    }

    uploadButton.addEventListener('click', async () => {
        const file = fileInput.files[0];
        if (!file) return;

        uploadButton.disabled = true;
        statusDiv.innerHTML = `<div class="spinner"></div> ${t('upload.analysing')}`;
        statusDiv.classList.remove('hidden', 'text-error', 'text-success');

        try {
            const result = await uploadCsv(file, document.getElementById('upload-account').value);
            if (result.status === 'info') {
                // Tot el fitxer ja era a la base de dades: no és cap error. Abans
                // sortia «Resposta inesperada del servidor» en tornar a pujar un
                // extracte ja importat.
                reviewSection.classList.add('hidden');
                statusDiv.textContent = t('upload.info', { message: result.message });
                uploadButton.disabled = false;
                return;
            }
            if (result.status === 'review') {
                // Tot entra marcat: el cas normal és importar-ho sencer i
                // descartar-ne quatre, no al revés. Menys l'altra pota d'un
                // traspàs ja desat: tornar-la a importar mouria el saldo dues vegades.
                // I menys el que sembla que ja hi és, apuntat a mà abans d'importar.
                // El que és en una altra moneda tampoc: 50 $ entrarien com a 50 €.
                openReview(result.data);
                statusDiv.textContent = t('upload.analysis-done');
                statusDiv.classList.add('text-success');
            } else {
                throw new Error(t('upload.unexpected-response'));
            }
        } catch (error) {
            statusDiv.textContent = t('upload.failed', { message: error.message });
            statusDiv.classList.add('text-error');
            uploadButton.disabled = false;
        }
    });

    /**
     * Files que passen el filtre de cerca, amb el seu índex original.
     *
     * L'índex ha de sobreviure al filtre: és el que lliga cada <tr> amb la seva
     * posició a currentReviewData, i sense ell una cerca desplaçaria les
     * edicions a un altre moviment.
     */
    function visibleRows() {
        const query = document.getElementById('review-search').value.trim().toLowerCase();
        const onlyDoubts = document.getElementById('review-doubts').checked;
        const rows = currentReviewData.map((transaction, index) => ({ transaction, index }));
        // Qui busca un moviment concret el vol trobar encara que estigui clar.
        if (!query) return onlyDoubts ? rows.filter(({ transaction }) => rowsToLook.has(transaction)) : rows;

        return rows.filter(({ transaction }) => [
            transaction.empresa, transaction.concepte_original, transaction.categoria, transaction.cost,
            // També pel tipus, per poder aïllar d'un cop tot el que entra.
            t(TYPES[typeOf(transaction)].etiqueta)
        ].some(field => String(field ?? '').toLowerCase().includes(query)));
    }

    function renderReviewTable() {
        const rows = visibleRows();

        reviewBody.innerHTML = rows.map(({ transaction, index }) => {
            // Si la categoria que proposa la IA no és a la llista oficial, el
            // navegador seleccionava la primera opció sense dir res i el
            // moviment s'acabava desant com a "Menjar i supermercat". Ara es
            // marca explícitament perquè es vegi que cal revisar-la.
            // Un bloc tampoc hi és: només s'hi ofereixen fulles, i si la IA en
            // proposa un, la fila ha de demanar que se'n triï una.
            const known = leafNames.has(transaction.categoria);

            const options = categoryOptions(categoriesList, {
                value: (category) => category.nom,
                selected: known ? transaction.categoria : null
            });

            const unknownOption = known
                ? ''
                : `<option value="" selected>${t('common.choose-category')}</option>`;

            // Un moviment descartat no s'ha de revisar: ni cal categoria ni ha
            // de cridar l'atenció com si li faltés alguna cosa. Un de dividit
            // tampoc: la categoria la porta cada part.
            const split = isSplit(transaction);
            const needsReview = transaction.inclos && !known && !split;

            const type = typeOf(transaction);
            const style = TYPES[type];

            return `
            <tr data-index="${index}" class="${needsReview ? 'row-needs-review' : ''} ${transaction.inclos ? '' : 'row-discarded'}">
                <td>
                    <input type="checkbox" name="inclos" ${transaction.inclos ? 'checked' : ''}
                           title="${t('upload.include-title')}">
                </td>
                <td>${escapeHtml(formatDate(transaction.data) || transaction.data)}</td>
                <td>
                    <select class="input input-sm" name="type"
                            title="${t('upload.type-title')}">
                        <option value="EXPENSE" ${type === 'EXPENSE' ? 'selected' : ''}>${t('common.expense')}</option>
                        <option value="INCOME" ${type === 'INCOME' ? 'selected' : ''}>${t('common.income')}</option>
                    </select>
                </td>
                <td>
                    <input type="text" class="input input-sm w-full" value="${escapeHtml(transaction.empresa || '')}" name="empresa" maxlength="255">
                    ${repeatedLine(transaction)}
                    ${currencyLine(transaction)}
                    ${transferCell(transaction)}
                    ${sharedLine(transaction)}
                    ${debtLine(transaction)}
                </td>
                <td>
                    ${split
                        ? `<span class="badge badge-secondary" title="${t('upload.split-title')}">${escapeHtml(t('transactions.split-in', { count: transaction.parts.length }))}</span>`
                        : `<select class="input input-sm w-full" name="categoria" ${needsReview ? 'required' : ''}>
                               ${unknownOption}${options}
                           </select>
                           ${isDoubtful(transaction)
                               ? `<div class="doubtful-category text-sm text-warning-dark mt-1">${t('upload.doubtful-category')}</div>`
                               : ''}`}
                </td>
                <td class="text-right ${style.classe}" style="white-space: nowrap;">
                    ${style.signe}${formatCurrency(transaction.cost)}
                </td>
                <td class="text-center">
                    ${split || isShared(transaction)
                        ? `<span class="text-muted" title="${t(split ? 'upload.split-excluded-title' : 'shared.review-excluded-title')}">—</span>`
                        : repaysSomething(transaction)
                            ? `<input type="checkbox" name="exclos" checked disabled
                                      title="${t('shared.review-repays-title')}">`
                        : isNeutralTransfer(transaction)
                            ? `<input type="checkbox" name="exclos" checked disabled
                                      title="${t('upload.neutral-title')}">`
                            : `<input type="checkbox" name="exclos" ${transaction.exclos_pressupost ? 'checked' : ''}
                                      title="${t('upload.exclude-title')}">`}
                </td>
                <td class="text-right" style="white-space: nowrap;">
                    ${canShare(transaction)
                        ? `<button type="button" class="btn btn-sm btn-outline" data-action="share-row" data-index="${index}"
                                   title="${t('shared.share-title')}">
                               <span class="material-symbols-outlined text-sm">group</span>
                           </button>`
                        : ''}
                    ${!split && !isShared(transaction) && !repaysSomething(transaction) && debts.length > 0
                        ? `<button type="button" class="btn btn-sm btn-outline" data-action="link-debt" data-index="${index}"
                                   title="${t('upload.debt-button-title')}">
                               <span class="material-symbols-outlined text-sm">handshake</span>
                           </button>`
                        : ''}
                    ${isRepayable(transaction) && !isDebtLinked(transaction) && (repaysSomething(transaction) || repaymentChoices().length > 0)
                        ? `<button type="button" class="btn btn-sm btn-outline" data-action="repay-row" data-index="${index}"
                                   title="${t('shared.repay-button-title')}">
                               <span class="material-symbols-outlined text-sm">call_received</span>
                           </button>`
                        : ''}
                    ${isShared(transaction)
                        ? ''
                        : `<button type="button" class="btn btn-sm btn-outline" data-action="split-row" data-index="${index}"
                                   title="${t('transactions.split-title')}">
                               <span class="material-symbols-outlined text-sm">call_split</span>
                           </button>`}
                </td>
            </tr>
            ${split ? transaction.parts.map(part => partRow(part, style)).join('') : ''}
            `;
        }).join('');

        const empty = document.getElementById('review-empty');
        empty.classList.toggle('hidden', rows.length > 0);
        empty.textContent = t(rowsToLook.size === 0 && !document.getElementById('review-search').value.trim()
            ? 'upload.all-clear' : 'upload.no-match');
        updateSummary();
    }

    /** Un traspàs entre comptes del dia a dia: no compta, i no es pot fer comptar. */
    const isNeutralTransfer = (transaction) => Boolean(transaction.compte_contrapart_id)
        && !transaction.traspas_registrat
        && !transferCounts(importAccount(), accountsById.get(transaction.compte_contrapart_id));

    /**
     * Si la fila és un traspàs, a quin compte. Una línia que ja és l'altra
     * pota d'un traspàs desat ho diu, i surt desmarcada.
     */
    function transferCell(transaction) {
        if (transaction.traspas_registrat) {
            const from = accountsById.get(transaction.compte_contrapart_id)?.nom || t('transfers.another-account');
            return `<div class="row-reason text-sm text-muted mt-1" title="${t('upload.registered-title')}">
                        ${escapeHtml(t('upload.registered', { account: from }))}
                    </div>`;
        }
        return `<select class="input input-sm w-full mt-1" name="traspas"
                        title="${t('upload.transfer-title')}">
                    ${counterpartOptions(accounts, importAccount()?.id, transaction.compte_contrapart_id)}
                </select>`;
    }

    /**
     * Si la IA no estava segura de la categoria i encara no l'ha tocada ningú.
     * Una que no és a la llista ja es demana triar-la, i una fila descartada o
     * dividida no en porta.
     */
    const isDoubtful = (transaction) => Boolean(transaction.categoria_dubtosa)
        && transaction.inclos && !isSplit(transaction) && leafNames.has(transaction.categoria);

    /** Si la fila s'assembla a un moviment ja desat, a quin: per això surt desmarcada. */
    function repeatedLine(transaction) {
        const stored = transaction.possible_repetit;
        if (!stored) return '';
        const key = stored.manual ? 'upload.repeated-manual' : 'upload.repeated-imported';
        return `<div class="row-reason text-sm text-warning-dark mt-1">
                    ${escapeHtml(t(key, { date: formatDate(stored.data), description: stored.descripcio }))}
                </div>`;
    }

    /** Una fila en una moneda que no és la del compte: per això surt desmarcada. */
    function currencyLine(transaction) {
        if (!transaction.moneda_extracte) return '';
        return `<div class="row-reason text-sm text-warning-dark mt-1">
                    ${escapeHtml(t('upload.other-currency', { currency: transaction.moneda_extracte }))}
                </div>`;
    }

    /** Una part, sota el seu moviment. Sense data-index: no és cap fila editable. */
    function partRow(part, style) {
        const debtName = part.deute_id > 0 ? debtsById.get(part.deute_id)?.nom : null;
        return `
            <tr class="text-sm">
                <td></td>
                <td></td>
                <td></td>
                <td class="text-muted">
                    <span class="material-symbols-outlined text-sm align-middle">subdirectory_arrow_right</span>
                    ${escapeHtml(part.descripcio || '')}
                    ${part.exclos_pressupost ? `<span class="badge badge-outline text-sm">${t('transactions.excluded-badge')}</span>` : ''}
                    ${debtName ? `<span class="badge badge-outline text-sm">${escapeHtml(t('transactions.debt-badge', { name: debtName }))}</span>` : ''}
                </td>
                <td><span class="badge badge-outline">${escapeHtml(leafNameById.get(part.category?.id) || '-')}</span></td>
                <td class="text-right ${style.classe}" style="white-space: nowrap;">
                    ${style.signe}${formatCurrency(part.import)}
                </td>
                <td></td>
                <td></td>
            </tr>
        `;
    }

    reviewBody.addEventListener('click', (event) => {
        const button = event.target.closest('button[data-action]');
        if (!button) return;
        const index = Number.parseInt(button.dataset.index, 10);
        const transaction = currentReviewData[index];
        if (!transaction) return;
        if (button.dataset.action === 'split-row') openSplitter(transaction);
        if (button.dataset.action === 'share-row') openShare(index);
        if (button.dataset.action === 'repay-row') openRepayment(index);
        if (button.dataset.action === 'link-debt') openDebtLink(index);
    });

    function updateSummary() {
        const chosen = currentReviewData.filter(transaction => transaction.inclos);
        const hidden = currentReviewData.length - visibleRows().length;
        const repeated = currentReviewData.filter(transaction => transaction.possible_repetit && !transaction.inclos).length;
        const doubtful = currentReviewData.filter(isDoubtful).length;

        // Els dos costats van separats: sumar-los en una sola xifra restaria
        // els ingressos de les despeses i no voldria dir res.
        const sumOf = (type) => chosen
            .filter(transaction => typeOf(transaction) === type)
            .reduce((sum, transaction) => sum + (Number.parseFloat(transaction.cost) || 0), 0);

        const spent = sumOf('EXPENSE');
        const earned = sumOf('INCOME');

        document.getElementById('review-summary').textContent = [
            t('upload.summary-selected', { chosen: chosen.length, total: currentReviewData.length }),
            t('upload.summary-spent', { amount: formatCurrency(spent) }),
            ...(earned > 0 ? [t('upload.summary-earned', { amount: formatCurrency(earned) })] : []),
            ...(repeated > 0 ? [t('upload.summary-repeated', { count: repeated })] : []),
            ...(doubtful > 0 ? [t('upload.summary-doubtful', { count: doubtful })] : []),
            ...(hidden > 0 && document.getElementById('review-search').value.trim() ? [t('upload.summary-hidden', { count: hidden })] : [])
        ].join(' · ');

        // D'un banc es pot no voler res: queda revisat i no torna a sortir.
        confirmButton.textContent = chosen.length === 0 && bankReview ? t('banks.discard-all')
            : chosen.length === currentReviewData.length ? t('upload.confirm-all')
                : t('upload.confirm-count', { count: chosen.length });
        confirmButton.disabled = chosen.length === 0 && !bankReview;
    }

    /**
     * Cada edició es desa a currentReviewData de seguida.
     *
     * La taula es repinta sencera en cercar o en marcar, i el que hi hagi
     * escrit als camps es perdria: només vivia al DOM. Es fa per delegació
     * perquè les files no existeixen quan s'enganxa el listener.
     */
    reviewBody.addEventListener('input', (event) => {
        const row = event.target.closest('tr[data-index]');
        if (!row) return;

        const record = currentReviewData[row.dataset.index];
        if (event.target.name === 'empresa') record.empresa = event.target.value;

        if (event.target.name === 'categoria') {
            record.categoria = event.target.value;
            // Triada per l'usuari: ja no és cap dubte de la IA.
            record.categoria_dubtosa = false;
            row.querySelector('.doubtful-category')?.remove();
            // La fila deixa d'estar marcada en triar-li categoria. Sense això
            // seguia en vermell fins al següent repintat i semblava que la
            // selecció no s'hagués desat.
            row.classList.toggle('row-needs-review', !record.categoria);
            event.target.required = !record.categoria;
            updateSummary();
        }

        if (event.target.name === 'type') {
            // Un pagament que passa a ingrés, o un Bizum que passa a despesa, ja
            // no és el que s'havia agrupat.
            if (isShared(record)) unshare(record);
            if (repaysSomething(record)) unlinkRepayment(record);
            record.type = event.target.value;
            // Canviar el tipus canvia el signe i el color de l'import, i també
            // de quin costat compta al resum: es repinta la fila sencera.
            renderReviewTable();
        }
    });

    reviewBody.addEventListener('change', (event) => {
        if (event.target.name === 'traspas') {
            const row = event.target.closest('tr[data-index]');
            if (!row) return;
            const record = currentReviewData[row.dataset.index];
            const counterpart = accountsById.get(Number.parseInt(event.target.value, 10));
            const wasNeutral = record.compte_contrapart_id
                && !transferCounts(importAccount(), accountsById.get(record.compte_contrapart_id));
            record.compte_contrapart_id = counterpart ? counterpart.id : null;
            // El mateix que farà el backend: entre comptes del dia a dia no
            // compta. Si la marca l'havia posat el traspàs, se'n va amb ell.
            if (counterpart && !transferCounts(importAccount(), counterpart)) {
                record.exclos_pressupost = true;
            } else if (wasNeutral) {
                record.exclos_pressupost = false;
            }
            renderReviewTable();
            return;
        }

        if (event.target.name !== 'inclos' && event.target.name !== 'exclos') return;

        const row = event.target.closest('tr[data-index]');
        if (!row) return;

        if (event.target.name === 'exclos') {
            currentReviewData[row.dataset.index].exclos_pressupost = event.target.checked;
            updateSummary();
            return;
        }

        currentReviewData[row.dataset.index].inclos = event.target.checked;
        // No es repinta la taula sencera: només canvia aquesta fila, i
        // repintar-la mouria l'scroll de l'usuari a dalt de tot.
        row.classList.toggle('row-discarded', !event.target.checked);
        updateSummary();
    });

    document.getElementById('review-search').addEventListener('input', renderReviewTable);
    document.getElementById('review-doubts').addEventListener('change', renderReviewTable);

    // Marquen i desmarquen el lot sencer, també el que la cerca amaga: així
    // "desmarcar-ho tot" sempre deixa zero, es miri el que es miri.
    document.getElementById('select-all').addEventListener('click', () => {
        currentReviewData.forEach(transaction => { transaction.inclos = true; });
        renderReviewTable();
    });

    document.getElementById('select-none').addEventListener('click', () => {
        currentReviewData.forEach(transaction => { transaction.inclos = false; });
        renderReviewTable();
    });

    confirmButton.addEventListener('click', async () => {
        // Les dades surten de currentReviewData i no del DOM: amb la cerca
        // activa, la taula només ensenya una part i llegir-ne les files
        // n'importaria una part.
        const accountId = Number.parseInt(document.getElementById('upload-account').value, 10);

        const confirmedData = currentReviewData
            .filter(transaction => transaction.inclos)
            // `inclos` i `torna_compartida` són de la pantalla, no del model:
            // el backend no els espera.
            .map(({ inclos, torna_compartida, ...transaction }) => ({
                ...transaction,
                // Tot el fitxer va al compte triat a dalt.
                ...(Number.isInteger(accountId) ? { account: { id: accountId } } : {}),
                exclos_pressupost: Boolean(transaction.exclos_pressupost),
                // Una línia reconeguda com l'altra pota d'un traspàs que l'usuari
                // torna a marcar és un altre moviment: desada com a traspàs,
                // tornaria a moure el saldo de l'altre compte.
                ...(transaction.traspas_registrat ? { compte_contrapart_id: -1 } : {})
            }));

        if (confirmedData.length === 0 && !bankReview) {
            statusDiv.textContent = t('upload.nothing-selected');
            statusDiv.classList.remove('hidden');
            return;
        }

        // Un Bizum que torna una despesa compartida el pagament de la qual no
        // s'importa: el backend no importaria res, millor dir-ho abans.
        const orphan = confirmedData.find(row => row.cobrament_de
            && !confirmedData.some(other => other.despesa_compartida?.clau === row.cobrament_de));
        if (orphan) {
            const payment = sharedPayment(orphan.cobrament_de);
            statusDiv.textContent = t('shared.review-payment-unchecked', {
                name: payment?.despesa_compartida.nom || payment?.empresa || t('common.unknown')
            });
            statusDiv.classList.remove('hidden');
            return;
        }

        // Només es valida el que s'importa: un moviment descartat pot quedar
        // sense categoria i no ha de bloquejar la resta. Un de dividit porta
        // la categoria a cada part.
        const missingCategory = confirmedData.some(transaction => !transaction.categoria && !isSplit(transaction));
        if (missingCategory) {
            const search = document.getElementById('review-search');
            if (search.value) {
                // Si la cerca amagava la fila incompleta, l'avís semblava fals.
                search.value = '';
                renderReviewTable();
            }
            statusDiv.textContent = t('upload.missing-category');
            statusDiv.classList.remove('hidden');
            return;
        }

        confirmButton.disabled = true;
        statusDiv.textContent = t('common.saving');
        statusDiv.classList.remove('hidden');

        try {
            const discarded = currentReviewData.length - confirmedData.length;
            const result = confirmedData.length > 0
                ? await confirmTransactions(confirmedData) : { message: t('banks.nothing-saved') };
            if (bankReview) {
                await closeBankReview(bankReview.id, bankReview.lastLineId);
                await banks.reload();
            }
            await reloadDebts();
            // Els descartats es diuen explícitament: si no, veure menys
            // moviments dels que tenia el fitxer sembla que se n'hagin perdut.
            statusDiv.textContent = t('upload.saved', { message: result.message || t('upload.saved-default') })
                + (discarded > 0 ? ' ' + t('upload.discarded', { count: discarded }) : '');
            closeReview();
            fileInput.value = '';
            uploadButton.disabled = true;
            setTimeout(() => {
                statusDiv.classList.add('hidden');
            }, 4000);
        } catch (error) {
            statusDiv.textContent = t('upload.save-failed', { message: error.message });
        } finally {
            // Es rehabilita sempre: si fallava, el botó quedava bloquejat.
            confirmButton.disabled = false;
        }
    });

    cancelButton.addEventListener('click', () => {
        closeReview();
        statusDiv.textContent = t('upload.cancelled');
        statusDiv.classList.remove('hidden');
        confirmButton.disabled = false;
        uploadButton.disabled = !fileInput.files.length;
    });

    const banks = await setUpBankConnections(document.getElementById('bank-connections'), {
        accounts,
        onReview: (review, id) => {
            const accountSelect = document.getElementById('upload-account');
            accountSelect.value = String(review.account_id);
            openReview(review.data, { id, lastLineId: review.fins_a });
            statusDiv.classList.add('hidden');
            reviewSection.scrollIntoView({ block: 'start' });
        }
    });

    // Arrossegar i deixar anar: la zona ho anunciava però no estava implementat.
    ['dragenter', 'dragover', 'dragleave', 'drop'].forEach(eventName => {
        dropZone.addEventListener(eventName, (event) => {
            event.preventDefault();
            event.stopPropagation();
        });
    });

    ['dragenter', 'dragover'].forEach(eventName => {
        dropZone.addEventListener(eventName, () => dropZone.classList.add('drag-over'));
    });

    ['dragleave', 'drop'].forEach(eventName => {
        dropZone.addEventListener(eventName, () => dropZone.classList.remove('drag-over'));
    });

    dropZone.addEventListener('drop', (event) => {
        const file = event.dataTransfer?.files?.[0];
        if (!file) return;

        if (!file.name.toLowerCase().endsWith('.csv')) {
            statusDiv.textContent = t('upload.csv-only');
            statusDiv.classList.remove('hidden');
            return;
        }

        fileInput.files = event.dataTransfer.files;
        fileInput.dispatchEvent(new Event('change'));
    });
}
