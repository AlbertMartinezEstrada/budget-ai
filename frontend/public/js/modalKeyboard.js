/**
 * El teclat als formularis que s'obren per sobre de la pàgina: en obrir-ne un,
 * el cursor va al primer camp, i Escape el tanca com el botó de cancel·lar.
 *
 * Es fa en un sol lloc i no a cada vista: totes fan servir la mateixa capa, i
 * les vistes noves ho tindran sense haver-hi de pensar.
 */
const LAYER = '.fixed.inset-0';
const CLOSE_BUTTON = '[id$="-close"], [id$="cancel"], [id$="cancel-btn"], [id^="cancel-"]';
const FIRST_FIELD = 'input:not([type="hidden"]):not([type="color"]):not(:disabled), select:not(:disabled), textarea:not(:disabled)';

const isVisible = (element) => element.offsetParent !== null;

export function setUpModalKeyboard(container) {
    document.addEventListener('keydown', event => {
        if (event.key !== 'Escape') return;
        const open = [...container.querySelectorAll(`${LAYER}:not(.hidden)`)].pop();
        const closeButton = open && [...open.querySelectorAll(CLOSE_BUTTON)].find(isVisible);
        closeButton?.click();
    });

    // En una pantalla tàctil, posar el cursor obre el teclat i tapa mig
    // formulari abans d'haver-lo pogut llegir.
    if (window.matchMedia('(pointer: coarse)').matches) return;
    new MutationObserver(changes => {
        for (const { target, oldValue } of changes) {
            const justOpened = target.matches(LAYER) && !target.classList.contains('hidden')
                && (oldValue || '').split(' ').includes('hidden');
            if (!justOpened || target.contains(document.activeElement)) continue;
            [...target.querySelectorAll(FIRST_FIELD)].find(isVisible)?.focus();
        }
    }).observe(container, { subtree: true, attributes: true, attributeFilter: ['class'], attributeOldValue: true });
}
