const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const html = fs.readFileSync(path.join(__dirname, '../../main/resources/static/loyalty-chat.html'), 'utf8');
const start = html.indexOf('    async function showBookingReview(');
const end = html.indexOf('    /* ── Chat bubble', start);
assert.ok(start >= 0 && end > start, 'Load the actual browser review function');
const source = html.slice(start, end);

for (const [name, response] of [
    ['204 with no draft', () => new Response(null, {status: 204})],
    ['legacy 200 with an empty body', () => new Response('', {status: 200})],
    ['200 with JSON null', () => new Response('null', {status: 200})]
]) {
    test(`ordinary chat succeeds when pending review returns ${name}`, async () => {
        const context = vm.createContext({URLSearchParams, fetch: async () => response()});
        vm.runInContext(source, context);
        // No DOM stubs: the function must return without attempting to render a card.
        await assert.doesNotReject(() => context.showBookingReview('conversation', 'QA2', 'HOTEL'));
    });
}

for (const env of ['LOCAL', 'QA2']) {
    test(`a pending booking still renders in ${env}`, async () => {
        const review = {
            draftId: 'draft-1', confirmationToken: 'browser-only-token', expiresAt: '2030-01-01T00:00:00Z',
            propertyCode: 'HOTEL', roomCode: 'KING', ratePlanCode: 'BAR', currency: 'USD',
            arrivalDate: '2027-01-01', departureDate: '2027-01-02', adults: 2, children: 0,
            guest: {firstName: 'Test', lastName: 'Guest'}, email: 'guest@example.com', cardLastFour: '1234',
            roomTotal: 100, policy: {totalTax: 10, taxBreakdown: [], depositAmount: 0,
                depositAmountType: 'AMOUNT', cancelDescription: 'Flexible'}
        };
        const element = () => ({children: [], setAttribute() {}, addEventListener() {},
            appendChild(child) { this.children.push(child); }});
        const chat = element();
        const fields = {acct: {value: 'conversation'}, env: {value: env}, props: {value: 'HOTEL'}};
        const context = vm.createContext({URLSearchParams, fetch: async () => new Response(JSON.stringify(review)),
            $: id => fields[id], document: {createElement: element}, chat, clearConfirmation() {}});
        vm.runInContext(source, context);
        await context.showBookingReview('conversation', env, 'HOTEL');
        assert.equal(chat.children.length, 1);
        assert.ok(chat.children[0].children.some(child => child.textContent === 'Confirm booking'));
    });
}
