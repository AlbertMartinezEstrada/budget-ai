import {
    getBankConnections, getBanks, startBankConnection, finishBankConnection, assignBankAccount,
    syncBankAccount, getBankReview, deleteBankConnection, escapeHtml
} from '../../api.js';
import { t, formatDate, getLocale } from '../../i18n.js';
import { dateInputValue } from '../../dates.js';
import { parseBankReturn } from '../../bankReturn.js';
import { submitOnce } from '../../submitOnce.js';

/** Els països on hi ha els bancs de cada dia; el nom surt en l'idioma de la pantalla. */
const COUNTRIES = ['ES', 'PT', 'AD', 'BE', 'DE', 'FR', 'IE', 'IT', 'LT', 'LU', 'NL'];

/** Per què va fallar l'última consulta (BankServiceException.Reason). */
const ERRORS = {
    LIMIT: 'banks.error-limit',
    EXPIRED: 'banks.error-expired',
    FAILED: 'banks.error-failed'
};

/**
 * Els bancs connectats, a dalt de la pantalla d'importar.
 *
 * @param accounts els comptes de l'aplicació
 * @param onReview rep la resposta de /review i l'id del compte del banc, i obre la taula de revisió
 * @return {{ reload: () => Promise<void> }}
 */
export async function setUpBankConnections(container, { accounts, onReview }) {
    container.innerHTML = `
        <div class="card mb-4">
            <div class="card-header">
                <h3 class="card-title">${t('banks.title')}</h3>
                <button id="bank-add" type="button" class="btn btn-primary btn-sm hidden">${t('banks.connect')}</button>
            </div>
            <div id="bank-list" class="space-y-4"></div>
            <form id="bank-form" class="hidden mt-4 space-y-4">
                <div class="flex flex-wrap items-end gap-2">
                    <div class="form-group" style="flex: 1; min-width: 10rem; margin: 0;">
                        <label for="bank-country">${t('banks.country')}</label>
                        <select id="bank-country" class="form-control">${countryOptions()}</select>
                    </div>
                    <div class="form-group" style="flex: 2; min-width: 12rem; margin: 0;">
                        <label for="bank-name">${t('banks.bank')}</label>
                        <select id="bank-name" class="form-control" required></select>
                    </div>
                    <button type="submit" class="btn btn-primary">${t('banks.continue')}</button>
                    <button type="button" id="bank-form-cancel" class="btn btn-outline">${t('common.cancel')}</button>
                </div>
            </form>
            <form id="bank-return" class="hidden mt-4 space-y-4">
                <p class="text-sm">${t('banks.step-authorise')}</p>
                <p id="bank-credentials" class="text-sm"></p>
                <a id="bank-link" class="btn btn-primary" target="_blank" rel="noopener noreferrer">${t('banks.open-bank')}</a>
                <div class="form-group">
                    <label for="bank-address">${t('banks.step-paste')}</label>
                    <input type="text" id="bank-address" class="form-control" autocomplete="off" required>
                    <p class="text-sm text-muted mt-1">${t('banks.paste-hint')}</p>
                </div>
                <div class="flex flex-wrap gap-2">
                    <button type="submit" class="btn btn-primary">${t('banks.finish')}</button>
                    <button type="button" id="bank-return-cancel" class="btn btn-outline">${t('common.cancel')}</button>
                </div>
            </form>
            <p id="bank-status" class="mt-3 text-sm hidden" role="status"></p>
        </div>
    `;

    const list = container.querySelector('#bank-list');
    const addButton = container.querySelector('#bank-add');
    const form = container.querySelector('#bank-form');
    const countrySelect = container.querySelector('#bank-country');
    const bankSelect = container.querySelector('#bank-name');
    const returnForm = container.querySelector('#bank-return');
    const status = container.querySelector('#bank-status');

    function say(message, isError = false) {
        status.textContent = message;
        status.classList.toggle('hidden', !message);
        status.classList.toggle('text-error', isError);
    }

    async function reload() {
        try {
            const overview = await getBankConnections();
            addButton.classList.toggle('hidden', !overview.configurat);
            list.innerHTML = overview.connexions.map(connection => connectionBlock(connection, accounts)).join('')
                || `<p class="text-sm text-muted">${t(overview.configurat ? 'banks.none' : 'banks.not-configured')}</p>`;
        } catch (error) {
            list.innerHTML = `<p class="text-sm text-error">${escapeHtml(error.message)}</p>`;
        }
    }

    async function loadBanks() {
        bankSelect.innerHTML = `<option value="">${t('common.loading')}</option>`;
        const country = countrySelect.value;
        try {
            const banks = await getBanks(country);
            // Potser mentrestant s'ha triat un altre país.
            if (countrySelect.value !== country) return;
            bankSelect.innerHTML = `<option value="">${t('banks.choose')}</option>`
                + banks.map(bank => `<option value="${escapeHtml(bank.nom)}">${escapeHtml(bank.proves
                    ? t('banks.beta', { name: bank.nom }) : bank.nom)}</option>`).join('');
        } catch (error) {
            bankSelect.innerHTML = '';
            say(error.message, true);
        }
    }

    /** Demana l'adreça del banc i ensenya els dos passos que queden. */
    async function start(bank, country) {
        const { url, web_del_banc: signInAtBank } = await startBankConnection(bank, country);
        // Ve de fora: res que no sigui una pàgina web normal.
        if (!/^https:\/\//.test(url)) throw new Error(t('upload.unexpected-response'));
        container.querySelector('#bank-link').href = url;
        const credentials = container.querySelector('#bank-credentials');
        credentials.textContent = t(signInAtBank ? 'banks.credentials-at-bank' : 'banks.credentials-unknown', { bank });
        credentials.classList.toggle('text-error', !signInAtBank);
        container.querySelector('#bank-address').value = '';
        form.classList.add('hidden');
        returnForm.classList.remove('hidden');
        say('');
    }

    async function finish(bankReturn) {
        if (!bankReturn) return say(t('banks.address-wrong'), true);
        if (bankReturn.error) return say(t('banks.cancelled', { reason: bankReturn.error }), true);
        try {
            const connection = await finishBankConnection(bankReturn);
            returnForm.classList.add('hidden');
            say(t('banks.connected', { bank: connection.banc }));
            await reload();
        } catch (error) {
            say(error.message, true);
        }
    }

    async function sync(bankAccountId) {
        say(t('banks.syncing'));
        try {
            const result = await syncBankAccount(bankAccountId);
            const pending = result.per_revisar > 0 ? t('banks.pending', { count: result.per_revisar }) : '';
            say(`${result.message} ${pending}`.trim());
        } catch (error) {
            say(error.message, true);
        }
        await reload();
    }

    addButton.addEventListener('click', () => {
        form.classList.remove('hidden');
        returnForm.classList.add('hidden');
        say('');
        loadBanks();
    });
    countrySelect.addEventListener('change', loadBanks);
    container.querySelector('#bank-form-cancel').addEventListener('click', () => form.classList.add('hidden'));
    container.querySelector('#bank-return-cancel').addEventListener('click', () => returnForm.classList.add('hidden'));

    form.addEventListener('submit', submitOnce(async () => {
        try {
            await start(bankSelect.value, countrySelect.value);
        } catch (error) {
            say(error.message, true);
        }
    }));

    returnForm.addEventListener('submit', submitOnce(() =>
        finish(parseBankReturn(container.querySelector('#bank-address').value))));

    list.addEventListener('submit', submitOnce(async (event) => {
        const accountForm = event.target;
        const bankAccountId = Number.parseInt(accountForm.dataset.id, 10);
        const accountId = Number.parseInt(accountForm.elements.account.value, 10);
        try {
            await assignBankAccount(bankAccountId, {
                account_id: Number.isInteger(accountId) ? accountId : -1,
                des_de: accountForm.elements.from.value || null
            });
        } catch (error) {
            say(error.message, true);
            return;
        }
        if (Number.isInteger(accountId)) {
            await sync(bankAccountId);
        } else {
            say(t('banks.unassigned'));
            await reload();
        }
    }));

    list.addEventListener('click', async (event) => {
        const button = event.target.closest('button[data-action]');
        if (!button) return;
        const id = Number.parseInt(button.dataset.id, 10);
        button.disabled = true;
        try {
            if (button.dataset.action === 'sync') await sync(id);
            if (button.dataset.action === 'review') await onReview(await getBankReview(id), id);
            if (button.dataset.action === 'renew') await start(button.dataset.bank, button.dataset.country);
            if (button.dataset.action === 'disconnect' && confirm(t('banks.disconnect-confirm', { bank: button.dataset.bank }))) {
                await deleteBankConnection(id);
                await reload();
            }
        } catch (error) {
            say(error.message, true);
        } finally {
            button.disabled = false;
        }
    });

    await reload();

    // Si l'aplicació té https (en un servidor), el banc hi torna directament.
    const bankReturn = parseBankReturn(window.location.search);
    if (bankReturn) {
        // Fora de l'adreça: el codi només serveix una vegada i recarregar el tornaria a enviar.
        history.replaceState(null, '', `${window.location.pathname}${window.location.hash}`);
        await finish(bankReturn);
    }

    return { reload };
}

function countryOptions() {
    const names = new Intl.DisplayNames([getLocale()], { type: 'region' });
    return COUNTRIES.map(code => `<option value="${code}">${escapeHtml(names.of(code))}</option>`).join('');
}

function connectionBlock(connection, accounts) {
    const bank = escapeHtml(connection.banc);
    return `
        <section class="border border-slate-200 dark:border-slate-700 rounded-xl p-4" data-bank-connection="${connection.id}">
            <div class="flex flex-wrap items-center justify-between gap-2 mb-3">
                <div>
                    <h4 class="font-semibold wrap-anywhere">${bank}</h4>
                    <p class="text-sm ${connection.caducada ? 'text-error' : 'text-muted'}">${escapeHtml(connection.caducada
                        ? t('banks.expired') : t('banks.valid-until', { date: formatDate(connection.valid_fins) }))}</p>
                </div>
                <div class="flex flex-wrap gap-2">
                    <button type="button" class="btn btn-sm ${connection.caducada ? 'btn-primary' : 'btn-outline'}" data-action="renew"
                            data-id="${connection.id}" data-bank="${bank}" data-country="${escapeHtml(connection.pais)}">${t('banks.renew')}</button>
                    <button type="button" class="btn btn-sm btn-outline" data-action="disconnect"
                            data-id="${connection.id}" data-bank="${bank}">${t('banks.disconnect')}</button>
                </div>
            </div>
            ${connection.comptes.map(account => accountBlock(account, accounts, connection.caducada)).join('')}
        </section>`;
}

function accountBlock(bankAccount, accounts, expired) {
    const name = [bankAccount.nom || t('banks.account'), bankAccount.iban_final ? `···· ${bankAccount.iban_final}` : '']
        .filter(Boolean).join(' ');
    const lastSync = bankAccount.actualitzat
        ? t('banks.synced-at', { date: formatDate(bankAccount.actualitzat, { dateStyle: 'short', timeStyle: 'short' }) })
        : t(bankAccount.account_id ? 'banks.never-synced' : 'banks.choose-account');
    // La caducitat ja surt a dalt, amb el botó de renovar.
    const error = bankAccount.error && !(expired && bankAccount.error === 'EXPIRED')
        ? t(ERRORS[bankAccount.error] || ERRORS.FAILED) : '';
    return `
        <div class="mt-3">
            <div class="flex flex-wrap items-center justify-between gap-2 mb-2">
                <p class="text-sm"><strong class="wrap-anywhere">${escapeHtml(name)}</strong>
                    <span class="text-muted">${escapeHtml(lastSync)}</span></p>
                ${bankAccount.account_id ? `
                    <div class="flex flex-wrap gap-2">
                        ${bankAccount.per_revisar > 0 ? `
                            <button type="button" class="btn btn-sm btn-primary" data-action="review"
                                    data-id="${bankAccount.id}">${escapeHtml(t('banks.review', { count: bankAccount.per_revisar }))}</button>` : ''}
                        ${expired ? '' : `
                            <button type="button" class="btn btn-sm btn-outline" data-action="sync"
                                    data-id="${bankAccount.id}">${t('banks.sync')}</button>`}
                    </div>` : ''}
            </div>
            ${error ? `<p class="text-sm text-error mb-2">${escapeHtml(error)}</p>` : ''}
            <form class="flex flex-wrap items-end gap-2" data-id="${bankAccount.id}">
                <div class="form-group" style="flex: 2; min-width: 11rem; margin: 0;">
                    <label for="bank-account-${bankAccount.id}">${t('banks.goes-to')}</label>
                    <select id="bank-account-${bankAccount.id}" name="account" class="form-control">
                        <option value="">${t('banks.nowhere')}</option>
                        ${accounts.map(account => `<option value="${account.id}" ${account.id === bankAccount.account_id ? 'selected' : ''}>
                            ${escapeHtml(account.nom)}</option>`).join('')}
                    </select>
                </div>
                <div class="form-group" style="flex: 1; min-width: 9rem; margin: 0;">
                    <label for="bank-from-${bankAccount.id}">${t('banks.from')}</label>
                    <input type="date" id="bank-from-${bankAccount.id}" name="from" class="form-control" required
                           max="${dateInputValue()}" value="${escapeHtml(bankAccount.des_de || dateInputValue())}">
                </div>
                <button type="submit" class="btn btn-outline">${t('common.save')}</button>
            </form>
            ${bankAccount.account_id ? '' : `<p class="text-sm text-muted mt-1">${t('banks.from-hint')}</p>`}
        </div>`;
}
