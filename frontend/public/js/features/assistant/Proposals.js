import { proposeCategories, confirmProposals, getCategories, escapeHtml, formatCurrency } from '../../api.js';
import { categoryOptions } from '../../categoryOptions.js';
import { t, formatDate } from '../../i18n.js';

/**
 * Categories proposades per als moviments que no en tenen. No es desa res fins
 * que es confirma, i cada una es pot treure o canviar abans.
 */
export function setUpProposals(section) {
    section.innerHTML = `
        <div class="card-body">
            <h3 class="card-title" id="proposals-title">${t('proposals.title')}</h3>
            <p class="text-sm text-slate-500 dark:text-slate-400 mt-1 mb-4">${t('proposals.intro')}</p>
            <button type="button" class="btn btn-outline" id="proposals-ask">${t('proposals.ask')}</button>
            <p id="proposals-message" class="text-sm mt-4" role="status"></p>
            <form id="proposals-form" hidden>
                <ul id="proposals-list" class="space-y-4 mt-4"></ul>
                <button type="submit" class="btn btn-primary mt-4">${t('proposals.save')}</button>
            </form>
        </div>
    `;
    const askButton = section.querySelector('#proposals-ask');
    const message = section.querySelector('#proposals-message');
    const form = section.querySelector('form');
    const list = section.querySelector('#proposals-list');
    const saveButton = form.querySelector('button[type="submit"]');

    function say(text, isError = false) {
        message.textContent = text;
        message.className = `text-sm mt-4 ${isError ? 'text-red-600 dark:text-red-400' : 'text-slate-500 dark:text-slate-400'}`;
    }

    /** Mentre es demana o es desa, cap dels dos botons: no es pot fer dues vegades. */
    async function busy(work) {
        askButton.disabled = saveButton.disabled = true;
        try {
            await work();
        } catch (error) {
            say(error.message, true);
        } finally {
            askButton.disabled = saveButton.disabled = false;
        }
    }

    askButton.addEventListener('click', () => busy(async () => {
        form.hidden = true;
        say(t('proposals.thinking'));
        const [proposals, categories] = await Promise.all([proposeCategories(), getCategories()]);
        list.innerHTML = proposals.map(proposal => proposalMarkup(proposal, categories)).join('');
        form.hidden = proposals.length === 0;
        say(proposals.length ? t('proposals.found', { count: proposals.length }) : t('proposals.nothing'));
    }));

    form.addEventListener('submit', (event) => {
        event.preventDefault();
        const approved = [...list.querySelectorAll('[data-proposal]')]
            .filter(row => row.querySelector('input').checked)
            .map(row => ({ id: Number(row.dataset.proposal), categoria: row.querySelector('select').value }));
        if (!approved.length) {
            say(t('proposals.none-chosen'), true);
            return;
        }
        busy(async () => {
            const { aplicades: applied, omeses: skipped } = await confirmProposals(approved);
            form.hidden = true;
            list.innerHTML = '';
            say([t('proposals.saved', { count: applied }), skipped ? t('proposals.skipped', { count: skipped }) : '']
                .filter(Boolean).join(' '));
        });
    });
}

function proposalMarkup({ moviment: transaction, categoria: category, motiu: reason }, categories) {
    const income = transaction.type === 'INCOME';
    const id = Number(transaction.id);
    const name = transaction.empresa || transaction.concepte_original || t('common.unknown');
    const details = [formatDate(transaction.data), transaction.descripcio_curta || transaction.concepte_original]
        .filter(Boolean).map(escapeHtml).join(' · ');
    // Totes les seccions, encara que sigui un ingrés: una devolució va a la categoria
    // de la despesa, i si la proposada no hi fos el navegador en triaria una altra.
    const options = categoryOptions(categories, { value: (candidate) => candidate.nom, selected: category });
    return `
        <li class="flex flex-wrap items-center gap-4" data-proposal="${id}">
            <label class="flex items-center gap-2 flex-1" style="min-width: 14rem;">
                <input type="checkbox" checked>
                <span style="min-width: 0; overflow-wrap: anywhere;">
                    <span class="font-medium">${escapeHtml(name)}</span>
                    <span class="font-medium whitespace-nowrap ${income ? 'text-success' : 'text-error'}">${income ? '+' : '−'}${formatCurrency(transaction.cost)}</span>
                    <span class="block text-sm text-slate-500 dark:text-slate-400">${details}</span>
                    <span class="block text-sm text-slate-500 dark:text-slate-400">${escapeHtml(reason || '')}</span>
                </span>
            </label>
            <select class="form-control" style="width: 16rem; max-width: 100%;"
                    aria-label="${escapeHtml(t('proposals.category-of', { name }))}">${options}</select>
        </li>`;
}
