// El tema, abans de pintar res. És un script normal i no un mòdul perquè els
// mòduls esperen que s'hagi llegit tota la pàgina, i mentrestant es veia en
// clar. La política de seguretat no deixa posar-lo dins de l'HTML. La clau és
// THEME_STORAGE_KEY, de theme.js.
(function () {
    try {
        var theme = localStorage.getItem('budget-ai-theme');
        var systemIsDark = window.matchMedia('(prefers-color-scheme: dark)').matches;
        if (theme === 'dark' || (theme === 'system' && systemIsDark)) {
            document.documentElement.classList.add('dark');
        }
    } catch (error) {
        // Sense localStorage, el tema es posa quan arriben els ajustos.
    }
})();
