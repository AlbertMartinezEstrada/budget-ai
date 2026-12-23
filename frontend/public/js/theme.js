/**
 * El tema: clar, fosc o el del sistema.
 *
 * El que mana és el dels ajustos del backend (com l'idioma). A més es recorda
 * en aquest navegador perquè themeBoot.js el posi abans de pintar res: sense
 * això, en fosc la pàgina feia un llampec blanc a cada càrrega i la pantalla
 * d'entrada, que encara no pot llegir els ajustos, sortia sempre en clar.
 */
export const THEME_STORAGE_KEY = 'budget-ai-theme';

const systemPrefersDark = () => window.matchMedia('(prefers-color-scheme: dark)');

let currentTheme = 'light';

/** Si amb aquest tema la pàgina va en fosc. */
export function isDark(theme, systemIsDark) {
    return theme === 'dark' || (theme === 'system' && systemIsDark);
}

/** Posa el tema i, si la pàgina canvia de clar a fosc o al revés, avisa els gràfics. */
export function showTheme(theme) {
    currentTheme = theme;
    try {
        localStorage.setItem(THEME_STORAGE_KEY, theme);
    } catch {
        // Sense localStorage només es perd recordar-lo abans d'entrar.
    }
    const root = document.documentElement;
    const dark = isDark(theme, systemPrefersDark().matches);
    const changed = root.classList.contains('dark') !== dark;
    root.classList.toggle('dark', dark);
    // La vista de Configuració, si és oberta, ha de dir el mateix.
    document.querySelectorAll('input[name="theme"]').forEach(radio => {
        radio.checked = radio.value === theme;
    });
    if (changed) document.dispatchEvent(new CustomEvent('themeChanged', { detail: { dark } }));
}

/** El botó de la capçalera i el canvi de tema del sistema amb la pàgina oberta. */
export function setUpTheme(onChoose) {
    document.getElementById('theme-toggle').addEventListener('click', () => {
        // Des de «Sistema», el botó tria el contrari del que es veu.
        onChoose(document.documentElement.classList.contains('dark') ? 'light' : 'dark');
    });
    systemPrefersDark().addEventListener('change', () => {
        if (currentTheme === 'system') showTheme('system');
    });
}
