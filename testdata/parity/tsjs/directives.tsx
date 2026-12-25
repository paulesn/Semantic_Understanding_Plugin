// @ts-expect-error
export function undescribed(value) {
    return value;
}

/** Doubles a value */
// @ts-expect-error
export function doubled(value) {
    return 2 * value;
}

/**
 * Halves a value
 */
// prettier-ignore
// eslint-disable-next-line no-magic-numbers
export function halved(value: number) {
    return value / 2;
}

/**
 * @param value Value to negate
 */
// eslint-disable-next-line no-magic-numbers
export function negated(value: number) {
    return -value;
}

// eslint-disable-next-line max-classes-per-file
@Component({ selector: 'rows' })
export class Rows {
    // biome-ignore lint/style: kept for the template
    @Input()
    set rows(value: number) {
        this.count = value;
    }
}

/** Sorted by hand */
/* eslint-disable-next-line max-classes-per-file */
export class Table {
    rows = 0;
}

/* istanbul ignore next */
export class Row {
    cells = 0;
}

/* eslint-disable no-console */
export class Matrix {
    a = 0;
}

/* eslint-disable no-magic-numbers */
// Fills the cells
export function fill(cells: number[]) {
    cells.fill(1);
}
/* eslint-enable no-magic-numbers */

export function statements(values: number[]) {
    // eslint-disable-next-line no-plusplus
    for (let i = 0; i < 3; i++) {
        values.push(i);
    }

    // Removes them again
    // eslint-disable-next-line no-plusplus
    for (let i = 0; i < 3; i++) {
        values.pop();
    }

    // Adds the last one
    /* istanbul ignore else */
    if (values.length < 3) {
        values.push(3);
    }

    /* istanbul ignore if */
    if (values.length > 3) {
        values.pop();
    }

    // ----------------------------
    // eslint-disable-next-line no-magic-numbers
    if (values.length > 0) {
        values.pop();
    }

    // @step: Check the result
    // eslint-disable-next-line no-magic-numbers
    if (values.length === 0) {
        return;
    }
    // @end

    switch (values.length) {
        case 1:
            values.pop();
        // falls through
        // eslint-disable-next-line no-magic-numbers
        case 2:
            values.pop();
            break;
    }

    try {
        values.pop();
    } catch (error) {
        // eslint-disable-next-line no-console
        console.log(error);
    }
}

export function List({ rows }: Props) {
    return (
        <ul>
            {/* @ts-expect-error */}
            {rows.map((row) => (
                <li>{row}</li>
            ))}
            {/* The other rows */}
            {/* eslint-disable-next-line react/jsx-key */}
            {rows.others.map((row) => (
                <li>{row}</li>
            ))}
        </ul>
    );
}
