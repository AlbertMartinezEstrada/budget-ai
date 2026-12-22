/**
 * El menú al mòbil. La barra lateral fa 280 px: en una pantalla de 390 deixava
 * 110 px al contingut. Per sota de 768 px (layout.css) queda plegada, i el botó
 * de la capçalera l'obre per sobre de la pàgina.
 *
 * Oberta és un diàleg: el que queda a sota no es pot tocar ni agafar el focus,
 * i es tanca amb el botó, amb Escape, tocant fora o triant una vista. A
 * l'ordinador és una barra com sempre, i no en porta res d'això.
 */
const SMALL_SCREEN = '(max-width: 767.98px)';

export function setUpMobileMenu() {
    const sidebar = document.getElementById('sidebar');
    const main = document.getElementById('main');
    const openButton = document.getElementById('menu-open');
    const closeButton = document.getElementById('menu-close');
    const smallScreen = window.matchMedia(SMALL_SCREEN);

    const isOpen = () => sidebar.classList.contains('open');

    const open = () => {
        sidebar.classList.add('open');
        sidebar.setAttribute('role', 'dialog');
        sidebar.setAttribute('aria-modal', 'true');
        openButton.setAttribute('aria-expanded', 'true');
        main.inert = true;
        closeButton.focus();
    };

    const close = ({ returnFocus = true } = {}) => {
        if (!isOpen()) return;
        sidebar.classList.remove('open');
        sidebar.removeAttribute('role');
        sidebar.removeAttribute('aria-modal');
        openButton.setAttribute('aria-expanded', 'false');
        main.inert = false;
        if (returnFocus) openButton.focus();
    };

    openButton.addEventListener('click', open);
    closeButton.addEventListener('click', () => close());
    document.getElementById('menu-backdrop').addEventListener('click', () => close());
    document.addEventListener('keydown', event => {
        if (event.key === 'Escape') close();
    });
    // Triar una vista ja porta on es volia anar.
    sidebar.addEventListener('click', event => {
        if (event.target.closest('[data-view]')) close();
    });
    // En girar la tauleta o eixamplar la finestra torna a ser una barra: sense
    // això, la pàgina es quedava bloquejada (inert) sense res obert.
    smallScreen.addEventListener('change', () => {
        if (!smallScreen.matches) close({ returnFocus: false });
    });
}
