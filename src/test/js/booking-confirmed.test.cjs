const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const html = fs.readFileSync(path.join(__dirname, '../../main/resources/static/loyalty-chat.html'), 'utf8');
const start = html.indexOf('    function bookingSummaryLines(');
const end = html.indexOf('    async function showBookingReview(', start);
assert.ok(start >= 0 && end > start, 'Load the actual browser summary functions');
const source = html.slice(start, end);

const review = {
    draftId: 'draft-1', confirmationToken: 'browser-only-token', propertyCode: 'HOTEL', roomCode: 'KING', ratePlanCode: 'BAR',
    currency: 'USD', arrivalDate: '2027-01-01', departureDate: '2027-01-03', adults: 2, children: 0,
    guest: {firstName: 'Test', lastName: 'Guest'}, email: 'review@example.com', cardLastFour: '1111'
};

// What CRS returned for a real booking (shape and values from a QA response; name and email replaced).
const full = {
    success: true, message: 'Reservation confirmed', confirmationCode: 'CEN4887', masterConfirmationCode: 'NNJP0FZBXUPCGY1',
    reservationId: 4887, status: 'Reserved', propertyCode: 'DEMO1', propertyName: 'Demo Hotel', roomTypeName: 'Day Room1',
    arrivalDate: '2026-12-03', departureDate: '2026-12-05', checkInTime: '17:00 pm', checkOutTime: '13:00 pm',
    numberOfAdults: 2, numberOfChildren: 0, firstName: 'Test', lastName: 'Guest', primaryEmail: 'result@example.com',
    totalAmount: 440.0, depositDue: 50.0, policyDescription: 'Midnight  policy'
};

function lines(result, rev = review) {
    const context = vm.createContext({});
    vm.runInContext(source, context);
    return Object.fromEntries(context.bookingSummaryLines(result, rev));
}

test('a full CRS result gives every line of the summary, taken from CRS', () => {
    const l = lines(full);
    assert.equal(l['Confirmation code'], 'CEN4887');
    assert.equal(l['Status'], 'Reserved');
    assert.equal(l['Property'], 'Demo Hotel (DEMO1)');
    assert.equal(l['Room'], 'Day Room1 (KING / BAR)');
    assert.equal(l['Stay'], '2026-12-03 to 2026-12-05');
    assert.equal(l['Check-in / check-out'], '17:00 pm / 13:00 pm');
    assert.equal(l['Guests'], '2 adults, 0 children');
    assert.equal(l['Guest'], 'Test Guest');
    assert.equal(l['Email'], 'result@example.com');
    assert.equal(l['Payment card ending'], '1111');
    assert.equal(l['Total'], '440.00 USD');
    assert.equal(l['Deposit due'], '50.00 USD');
    assert.equal(l['Policy'], 'Midnight policy', 'repeated whitespace in the CRS text is collapsed');
    assert.equal(l['Master confirmation code'], 'NNJP0FZBXUPCGY1');
});

test('lines CRS left empty are left out, and the draft fills what it can', () => {
    const l = lines({success: true, confirmationCode: 'CEN1', status: null, totalAmount: 0, depositDue: 0,
        numberOfAdults: 0, numberOfChildren: 0, masterConfirmationCode: 'CEN1', policyDescription: '  '});
    assert.deepEqual(Object.keys(l), ['Confirmation code', 'Property', 'Room', 'Stay', 'Guests', 'Guest', 'Email', 'Payment card ending']);
    assert.equal(l['Property'], 'HOTEL');
    assert.equal(l['Room'], 'KING / BAR');
    assert.equal(l['Stay'], '2027-01-01 to 2027-01-03');
    assert.equal(l['Guests'], '2 adults, 0 children');
    assert.equal(l['Guest'], 'Test Guest');
    assert.equal(l['Email'], 'review@example.com');
    assert.ok(!('Master confirmation code' in l), 'a master code equal to the confirmation code adds nothing');
    assert.ok(!('Total' in l) && !('Deposit due' in l));
});

test('showBookingConfirmed replaces the review card with text only', () => {
    const made = [];
    const node = tag => {
        const n = {tag, children: [], className: '', textContent: '', attrs: {}, classes: new Set(),
            setAttribute(k, v) { this.attrs[k] = v; }, appendChild(c) { this.children.push(c); },
            replaceChildren() { this.children = []; }, classList: null};
        n.classList = {add: c => n.classes.add(c)};
        made.push(n);
        return n;
    };
    const context = vm.createContext({document: {createElement: node, createTextNode: text => ({text})}});
    vm.runInContext(source, context);
    const card = node('section');
    card.children.push({stale: 'Review your booking'});

    // a hostile value from the hotel system must be shown as text, never parsed
    context.showBookingConfirmed(card, review, {...full, propertyName: '<img src=x onerror=alert(1)>'});

    assert.deepEqual(card.children[0].textContent, 'Booking confirmed');
    assert.ok(!card.children.some(c => c.stale), 'the review lines are gone');
    assert.ok(card.classes.has('booking-confirmed'));
    assert.equal(card.attrs['aria-label'], 'Booking confirmed');
    const code = card.children[1];
    assert.equal(code.className, 'booking-code');
    assert.equal(code.children[0].textContent, 'Confirmation code: ');
    assert.equal(code.children[1].text, 'CEN4887');
    const property = card.children.find(c => c.children[0] && c.children[0].textContent === 'Property: ');
    assert.equal(property.children[1].text, '<img src=x onerror=alert(1)> (DEMO1)');
    assert.ok(made.every(n => !('innerHTML' in n)), 'no innerHTML is used');
});

test('the confirm handler swaps the card, keeps it in the chat and survives the next message', () => {
    const handlerStart = html.indexOf('    async function showBookingReview(');
    const handler = html.slice(handlerStart, html.indexOf('/* ── Flowcharts', handlerStart));
    assert.match(handler, /showBookingConfirmed\(card, review, result\)/);
    assert.match(handler, /if \(confirmationCard === card\) confirmationCard = null;/,
        'the card must stop being tracked, or the next chat message removes the summary');
    assert.ok(!handler.includes("status.textContent = 'Reservation confirmed: '"), 'the one-line status is gone');
});
