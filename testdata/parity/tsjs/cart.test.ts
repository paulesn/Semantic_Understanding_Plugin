import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

describe('cart', () => {
    let cart: Cart;

    beforeEach(async () => {
        cart = await createCart();
    });

    afterEach(() => { vi.restoreAllMocks(); });

    /** Regression test for #42. */
    it('adds items', () => {
        cart.add('apple');
        expect(cart.items).toEqual(['apple']);
    });

    it.skip(`handles ${quantity} items at once`, async () => {
        await cart.addMany(quantity);
    });

    it.each([
        [1, 2, 3],
        [2, 2, 4],
    ])('adds %i and %i', (a, b, sum) => {
        expect(a + b).toBe(sum);
    });

    test.each`
        price | tax
        ${10} | ${2}
    `('taxes $price', ({ price, tax }) => {
        expect(taxOf(price)).toBe(tax);
    });

    context.on('done', () => {
        report();
    });
});
