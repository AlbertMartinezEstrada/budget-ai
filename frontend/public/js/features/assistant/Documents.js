import { getDocuments, uploadDocument, deleteDocument, askDocuments, escapeHtml } from '../../api.js';
import { t } from '../../i18n.js';
import { setUpConversation } from './Conversation.js';

/** Els PDF als quals es pot preguntar: pujar-ne, treure'n i preguntar. */
export async function setUpDocuments(section) {
    section.innerHTML = `
        <div class="card-body">
            <h3 class="card-title" id="documents-title">${t('documents.title')}</h3>
            <p class="text-sm text-slate-500 dark:text-slate-400 mt-1 mb-4">${t('documents.intro')}</p>
            <ul id="documents-list" class="space-y-2 mb-4"></ul>
            <form id="documents-upload" class="flex flex-wrap items-end gap-2 mb-4">
                <div class="flex-1" style="min-width: 14rem;">
                    <label class="block text-sm font-medium mb-1" for="documents-file">${t('documents.file')}</label>
                    <input type="file" id="documents-file" class="form-control" accept="application/pdf,.pdf" required>
                </div>
                <button type="submit" class="btn btn-outline">${t('documents.upload')}</button>
            </form>
            <p id="documents-message" class="text-sm mb-4" role="status"></p>
            <div id="documents-conversation"></div>
        </div>
    `;
    const list = section.querySelector('#documents-list');
    const message = section.querySelector('#documents-message');
    const form = section.querySelector('#documents-upload');
    const fileInput = section.querySelector('#documents-file');
    const uploadButton = form.querySelector('button');

    function say(text, isError = false) {
        message.textContent = text;
        message.className = `text-sm mb-4 ${isError ? 'text-red-600 dark:text-red-400' : 'text-slate-500 dark:text-slate-400'}`;
    }

    async function refresh() {
        const documents = await getDocuments();
        list.innerHTML = documents.length
            ? documents.map(({ nom: name, pagines: pages }) => `
                <li class="flex items-center justify-between gap-4">
                    <span style="min-width: 0; overflow-wrap: anywhere;">
                        <span class="font-medium">${escapeHtml(name)}</span>
                        <span class="text-sm text-slate-500 dark:text-slate-400">${escapeHtml(t('documents.pages', { count: pages }))}</span>
                    </span>
                    <button type="button" class="btn btn-sm btn-outline" data-delete-document="${escapeHtml(name)}"
                            aria-label="${escapeHtml(t('documents.delete-named', { name }))}">${t('documents.delete')}</button>
                </li>`).join('')
            : `<li class="text-sm text-slate-500 dark:text-slate-400">${t('documents.empty')}</li>`;
    }

    form.addEventListener('submit', async (event) => {
        event.preventDefault();
        uploadButton.disabled = true;
        say(t('documents.uploading'));
        try {
            const stored = await uploadDocument(fileInput.files[0]);
            form.reset();
            say(t('documents.uploaded', { name: stored.nom }));
            await refresh();
        } catch (error) {
            say(error.message, true);
        } finally {
            uploadButton.disabled = false;
        }
    });

    list.addEventListener('click', async (event) => {
        const button = event.target.closest('[data-delete-document]');
        if (!button || !confirm(t('documents.delete-confirm', { name: button.dataset.deleteDocument }))) return;
        button.disabled = true;
        try {
            await deleteDocument(button.dataset.deleteDocument);
            say('');
        } catch (error) {
            say(error.message, true);
        }
        await refresh().catch(error => say(error.message, true));
    });

    setUpConversation(section.querySelector('#documents-conversation'), {
        prefix: 'documents',
        askFor: async (question) => {
            const { resposta: text, fonts: sources } = await askDocuments(question);
            const cited = sources.map(({ document: name, pagina: page }) => t('documents.source', { name, page }));
            return { text, note: cited.length ? t('documents.sources', { sources: cited.join(' · ') }) : '' };
        },
    });
    await refresh().catch(error => say(error.message, true));
}
