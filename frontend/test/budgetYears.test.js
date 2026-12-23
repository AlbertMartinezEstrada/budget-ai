import { test } from 'node:test';
import assert from 'node:assert/strict';
import { budgetYears } from '../public/js/budgetYears.js';

test('al desembre ja es pot obrir l\'any que ve', () => {
    assert.deepEqual(budgetYears(new Date(2026, 11, 22)), [2027, 2026, 2025, 2024, 2023, 2022, 2021]);
});
