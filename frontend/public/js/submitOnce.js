/**
 * Embolcalla el `submit` d'un formulari perquè un doble clic no desi dues
 * vegades: mentre la primera petició no acaba, el botó està bloquejat i els
 * altres enviaments s'ignoren. Sense això, dos clics creaven dues
 * transferències i movien els diners dues vegades.
 *
 *     form.addEventListener('submit', submitOnce(handleSubmit));
 *
 * `handleSubmit` ha d'esperar (`await`) tot el que fa: el bloqueig dura el que
 * dura la seva promesa.
 */
export function submitOnce(handleSubmit) {
    let saving = false;
    return async (event) => {
        // Sempre, també en el segon clic: si no, el navegador enviaria el
        // formulari pel seu compte i recarregaria la pàgina.
        event.preventDefault();
        if (saving) return;

        const submitButton = event.target.querySelector('button[type="submit"]');
        saving = true;
        if (submitButton) submitButton.disabled = true;
        try {
            await handleSubmit(event);
        } finally {
            // També si falla: s'ha de poder corregir i tornar a desar.
            saving = false;
            if (submitButton) submitButton.disabled = false;
        }
    };
}
