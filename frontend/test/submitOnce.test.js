import { test } from 'node:test';
import assert from 'node:assert/strict';
import { submitOnce } from '../public/js/submitOnce.js';

function fakeSubmit() {
    const button = { disabled: false };
    let prevented = 0;
    return {
        button,
        prevented: () => prevented,
        event: { target: { querySelector: () => button }, preventDefault: () => { prevented++; } }
    };
}

test('un doble clic desa una sola vegada', async () => {
    const { event, button, prevented } = fakeSubmit();
    let saved = 0;
    let finishRequest;
    const onSubmit = submitOnce(async () => {
        saved++;
        await new Promise(resolve => { finishRequest = resolve; });
    });

    const first = onSubmit(event);
    await onSubmit(event);

    assert.equal(saved, 1);
    assert.equal(button.disabled, true);
    assert.equal(prevented(), 2, 'el segon clic no pot enviar el formulari pel seu compte');

    finishRequest();
    await first;
    assert.equal(button.disabled, false);
});

test('després de desar es pot tornar a desar', async () => {
    const { event } = fakeSubmit();
    let saved = 0;
    const onSubmit = submitOnce(async () => { saved++; });

    await onSubmit(event);
    await onSubmit(event);

    assert.equal(saved, 2);
});

test('si falla, el botó no es queda bloquejat', async () => {
    const { event, button } = fakeSubmit();
    const onSubmit = submitOnce(async () => { throw new Error('sense connexió'); });

    await assert.rejects(onSubmit(event), /sense connexió/);

    assert.equal(button.disabled, false);
});
