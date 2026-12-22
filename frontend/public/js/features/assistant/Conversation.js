import { escapeHtml } from '../../api.js';
import { t } from '../../i18n.js';

/** El mateix límit que el backend (AssistantService.MAX_QUESTION_LENGTH). */
const MAX_QUESTION_LENGTH = 500;

/**
 * Un camp per preguntar i, a sobre, les preguntes amb les respostes. Només viu en
 * aquesta pantalla: cada pregunta s'envia sola, sense les anteriors.
 *
 * @param prefix per als id dels elements
 * @param askFor async (pregunta) => { text, note }; note, opcional, surt a sota en petit
 * @returns ask(pregunta), per preguntar sense passar pel camp
 */
export function setUpConversation(section, { prefix, askFor }) {
    section.innerHTML = `
        <div id="${prefix}-log" class="space-y-4" role="log"></div>
        <form id="${prefix}-form" class="flex flex-wrap items-end gap-2 mt-4">
            <div class="flex-1" style="min-width: 14rem;">
                <label class="block text-sm font-medium mb-1" for="${prefix}-question">${t('assistant.question')}</label>
                <input type="text" id="${prefix}-question" class="input w-full" required
                       maxlength="${MAX_QUESTION_LENGTH}" autocomplete="off" enterkeyhint="send">
            </div>
            <button type="submit" class="btn btn-primary">${t('assistant.ask')}</button>
        </form>
    `;
    const form = section.querySelector('form');
    const input = section.querySelector('input');
    const log = section.querySelector('[role="log"]');
    const askButton = form.querySelector('button[type="submit"]');

    async function ask(question) {
        // Una pregunta cada vegada: amb dues alhora, la resposta de la primera
        // podria sortir sota la segona.
        if (askButton.disabled) return;
        input.value = question;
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
            const { text, note } = await askFor(question);
            answer.textContent = text;
            answer.classList.remove('text-slate-500', 'dark:text-slate-400');
            if (note) {
                const noteLine = document.createElement('p');
                noteLine.className = 'answer-note mt-1 text-sm text-slate-500 dark:text-slate-400';
                noteLine.style.overflowWrap = 'anywhere';
                noteLine.textContent = note;
                entry.append(noteLine);
            }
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
    return ask;
}
