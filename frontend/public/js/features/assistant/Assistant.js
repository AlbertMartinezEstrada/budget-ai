import { askAssistant, escapeHtml } from '../../api.js';
import { t } from '../../i18n.js';

/** El mateix límit que el backend (AssistantService.MAX_QUESTION_LENGTH). */
const MAX_QUESTION_LENGTH = 500;

const EXAMPLES = ['assistant.example-category', 'assistant.example-most', 'assistant.example-latest'];

/**
 * Preguntes sobre les despeses. La conversa només viu en aquesta pantalla: cada
 * pregunta s'envia sola, sense les anteriors.
 */
export async function initAssistant(container) {
    container.innerHTML = `
        <div class="page-header mb-6">
            <h2 class="text-2xl font-bold text-slate-800 dark:text-slate-100">${t('nav.assistant')}</h2>
            <p class="text-sm text-slate-500 dark:text-slate-400 mt-1">${t('assistant.intro')}</p>
        </div>
        <div class="card">
            <div class="card-body">
                <div id="assistant-examples" class="flex flex-wrap gap-2 mb-4">
                    ${EXAMPLES.map(key => `<button type="button" class="btn btn-sm btn-outline text-left" data-example="${key}">${t(key)}</button>`).join('')}
                </div>
                <div id="assistant-log" class="space-y-4" role="log"></div>
                <form id="assistant-form" class="flex flex-wrap items-end gap-2 mt-4">
                    <div class="flex-1" style="min-width: 14rem;">
                        <label class="block text-sm font-medium mb-1" for="assistant-question">${t('assistant.question')}</label>
                        <input type="text" id="assistant-question" class="input w-full" required
                               maxlength="${MAX_QUESTION_LENGTH}" autocomplete="off" enterkeyhint="send">
                    </div>
                    <button type="submit" class="btn btn-primary">${t('assistant.ask')}</button>
                </form>
                <p class="text-sm text-slate-500 dark:text-slate-400 mt-4">${t('assistant.privacy')}</p>
            </div>
        </div>
    `;

    const form = container.querySelector('#assistant-form');
    const input = container.querySelector('#assistant-question');
    const log = container.querySelector('#assistant-log');
    const askButton = form.querySelector('button[type="submit"]');

    async function ask(question) {
        // Una pregunta cada vegada: amb dues alhora, la resposta de la primera
        // podria sortir sota la segona.
        if (askButton.disabled) return;
        askButton.disabled = true;
        // Que el lector de pantalla digui la resposta, i no el «Consultant…».
        log.setAttribute('aria-busy', 'true');
        const entry = document.createElement('div');
        entry.innerHTML = `
            <p class="font-medium">${escapeHtml(question)}</p>
            <p class="answer mt-1 text-slate-500 dark:text-slate-400" style="white-space: pre-line; overflow-wrap: anywhere;">${t('assistant.thinking')}</p>`;
        log.append(entry);
        const answer = entry.querySelector('.answer');
        try {
            answer.textContent = await askAssistant(question);
            answer.classList.remove('text-slate-500', 'dark:text-slate-400');
            input.value = '';
        } catch (error) {
            // La pregunta es queda escrita, per tornar-la a enviar.
            answer.textContent = error.message;
            answer.className = 'answer mt-1 text-red-600 dark:text-red-400';
        } finally {
            askButton.disabled = false;
            log.removeAttribute('aria-busy');
        }
    }

    // Sense gestionar la tecla Enter a mà: el formulari ja s'envia sol, i també
    // va bé amb els teclats que la fan servir per triar caràcters.
    form.addEventListener('submit', (event) => {
        event.preventDefault();
        const question = input.value.trim();
        if (question) ask(question);
    });
    container.querySelector('#assistant-examples').addEventListener('click', (event) => {
        const example = event.target.closest('[data-example]');
        if (!example) return;
        input.value = t(example.dataset.example);
        ask(input.value);
    });
}
