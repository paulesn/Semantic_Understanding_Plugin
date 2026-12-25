/* eslint-disable no-console */
const TEMPLATE = `
// @step: Not a marker
// not a comment
// @end
`;

// region Public API

/** Imports orders from a CSV file. */
export function importOrders(csv: string): Order[] {
    // @step(validation): Check the header
    // Every column has to be present.
    // @desc: The order of columns does not matter.
    const [header, ...rows] = csv.split('\n');
    if (header !== 'id;total') {
        throw new Error(`Unexpected header: ${header}`); // keep in sync with the exporter
    }
    // @end

    // @step(transform): Parse the rows
    const orders: Order[] = [];
    // One order per line
    for (const row of rows) {
        // @step: Split into cells
        const [id, total] = row.split(';');
        orders.push({ id, total: Number(total) }); // totals are in cents
        // @end
    }
    // @end

    const url = 'https://example.com//orders'; // sync target
    const pattern = /\/\/ @step: nope/;
    // eslint-disable-next-line no-alert
    if (pattern.test(url)) {
        alert("// @end"); /* trailing block comment */
    }

    // TODO: report skipped rows
    return orders;
}

// endregion

//#region Internals
const separator = '//';
//#endregion

/* @step: block comments are not markers */
export const parts = 'a//b'.split(separator);
/* @end */
