/** A signed-in person. */
export interface User extends Entity, Timestamps {
    id: string;
    /** Used in greetings. */
    name: string;
    rename(to: string): void;
}

/**
 * Result of an operation that can fail.
 *
 * @template T Value on success.
 */
export type Result<T, E = Error> =
    | { ok: true; value: T }
    | { ok: false; error: E };

type Unwrap<T> = T extends Promise<infer U>
    ? Unwrap<U>
    : T;

// Makes selected keys optional
type PartialBy<T, K extends keyof T> = {
    [P in keyof T as P extends K ? P : never]?: T[P];
};

type Id = string;

export const enum Direction {
    Up = 'UP',
    Down = 'DOWN',
}

/** Everything about money. */
export namespace Billing.Money {
    export interface Amount {
        cents: number;
        currency: string;
    }

    export function add(a: Amount, b: Amount): Amount {
        return { cents: a.cents + b.cents, currency: a.currency };
    }
}

declare module 'legacy-lib' {
    export function init(options: {
        debug: boolean;
    }): void;
}

declare global {
    interface Window {
        __STATE__: User;
    }
}
