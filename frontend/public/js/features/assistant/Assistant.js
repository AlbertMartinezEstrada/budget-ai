import { askAssistant, escapeHtml } from '../../api.js';
import { t } from '../../i18n.js';
import { setUpConversation } from './Conversation.js';
import { setUpDocuments } from './Documents.js';
import { setUpProposals } from './Proposals.js';

const EXAMPLES = ['assistant.example-category', 'assistant.example-most', 'assistant.example-latest'];

/** Preguntes sobre les despeses, categories proposades i preguntes sobre els documents pujats. */
export async function initAssistant(container) {
    container.innerHTML = `
        <div class="page-header mb-6">
            <h2 class="text-2xl font-bold text-slate-800 dark:text-slate-100">${t('nav.assistant')}</h2>
            <p class="text-sm text-slate-500 dark:text-slate-400 mt-1">${t('assistant.intro')}</p>
        </div>
        <div class="card mb-6">
            <div class="card-body">
                <div id="assistant-examples" class="flex flex-wrap gap-2 mb-4">
                    ${EXAMPLES.map(key => `<button type="button" class="btn btn-sm btn-outline text-left" data-example="${key}">${escapeHtml(t(key))}</button>`).join('')}
                </div>
                <div id="assistant-conversation"></div>
                <p class="text-sm text-slate-500 dark:text-slate-400 mt-4">${t('assistant.privacy')}</p>
            </div>
        </div>
        <section class="card mb-6" id="assistant-proposals" aria-labelledby="proposals-title"></section>
        <section class="card" id="assistant-documents" aria-labelledby="documents-title"></section>
    `;

    const ask = setUpConversation(container.querySelector('#assistant-conversation'), {
        prefix: 'assistant',
        askFor: async (question) => ({ text: await askAssistant(question) }),
    });
    container.querySelector('#assistant-examples').addEventListener('click', (event) => {
        const example = event.target.closest('[data-example]');
        if (example) ask(t(example.dataset.example));
    });
    setUpProposals(container.querySelector('#assistant-proposals'));
    await setUpDocuments(container.querySelector('#assistant-documents'));
}
