import { test } from 'node:test';
import assert from 'node:assert/strict';
import { latestRequest } from '../public/js/latestRequest.js';

test('només és vigent l\'última càrrega, encara que la primera respongui després', async () => {
    const startRequest = latestRequest();
    const painted = [];
    const load = async (month, delay) => {
        const isLatest = startRequest();
        await new Promise(resolve => setTimeout(resolve, delay));
        if (isLatest()) painted.push(month);
    };

    await Promise.all([load('gener', 30), load('febrer', 1)]);

    assert.deepEqual(painted, ['febrer']);
});

test('cada vista porta el seu compte', () => {
    const budgets = latestRequest();
    const transactions = latestRequest();
    const isLatestBudget = budgets();
    transactions();
    assert.equal(isLatestBudget(), true);
});
