// @ts-nocheck

/** An order as stored in the database. */
interface Order {
    readonly id: number; // assigned by the database
    readonly items: readonly string[];
    total: number; // in cents, including taxes
    paid: boolean;
}

const RETRIES = 3; // the gateway drops about 1% of all requests
const TIMEOUT_MS = 2_000;

// Orders above this amount need a second approval
const APPROVAL_LIMIT = 500_00; // cents

export async function load(connection: Connection, id: number): Promise<Order> {
    const url = `https://orders.example.com/${id}`; // not a comment: the scheme of the URL
    for (let attempt = 0; attempt < RETRIES; attempt++) {
        const response = await connection.get(url, TIMEOUT_MS);
        if (response.ok) {
            return response.json(); // validated by the gateway
        }
        await pause(attempt * 100); // back off linearly
    }
    throw new Error(`Order ${id} could not be loaded`);
}

function pause(milliseconds: number): Promise<void> {
    return new Promise((resolve) => setTimeout(resolve, milliseconds));
}

export function shipBooks(order: Order): number {
    let weight = 0; // grams
    for (const item of order.items) {
        weight += item.length * 10; // rough estimate for books
    }
    if (weight > 1000) {
        order.total += 100; // surcharge for heavy parcels
    }
    return weight;
}

export function shipMusic(order: Order): number {
    let weight = 0; // grams
    for (const item of order.items) {
        weight += item.length * 11; // rough estimate for music
    }
    if (weight > 2000) {
        order.total += 200; // surcharge for heavy parcels
    }
    return weight;
}

export function shipGames(order: Order): number {
    let weight = 0; // grams
    for (const item of order.items) {
        weight += item.length * 12; // rough estimate for games
    }
    if (weight > 3000) {
        order.total += 300; // surcharge for heavy parcels
    }
    return weight;
}

export function shipTools(order: Order): number {
    let weight = 0; // grams
    for (const item of order.items) {
        weight += item.length * 13; // rough estimate for tools
    }
    if (weight > 4000) {
        order.total += 400; // surcharge for heavy parcels
    }
    return weight;
}

export function shipGarden(order: Order): number {
    let weight = 0; // grams
    for (const item of order.items) {
        weight += item.length * 14; // rough estimate for garden
    }
    if (weight > 5000) {
        order.total += 500; // surcharge for heavy parcels
    }
    return weight;
}

export function shipKitchen(order: Order): number {
    let weight = 0; // grams
    for (const item of order.items) {
        weight += item.length * 15; // rough estimate for kitchen
    }
    if (weight > 6000) {
        order.total += 600; // surcharge for heavy parcels
    }
    return weight;
}

export function shipToys(order: Order): number {
    let weight = 0; // grams
    for (const item of order.items) {
        weight += item.length * 16; // rough estimate for toys
    }
    if (weight > 7000) {
        order.total += 700; // surcharge for heavy parcels
    }
    return weight;
}

export function shipSports(order: Order): number {
    let weight = 0; // grams
    for (const item of order.items) {
        weight += item.length * 17; // rough estimate for sports
    }
    if (weight > 8000) {
        order.total += 800; // surcharge for heavy parcels
    }
    return weight;
}

export function shipTravel(order: Order): number {
    let weight = 0; // grams
    for (const item of order.items) {
        weight += item.length * 18; // rough estimate for travel
    }
    if (weight > 9000) {
        order.total += 900; // surcharge for heavy parcels
    }
    return weight;
}

export function shipOffice(order: Order): number {
    let weight = 0; // grams
    for (const item of order.items) {
        weight += item.length * 19; // rough estimate for office
    }
    if (weight > 10000) {
        order.total += 1000; // surcharge for heavy parcels
    }
    return weight;
}

export function Receipt({ order }: { order: Order }) {
    const euros = order.total / 100; // cents are fine for display
    return (
        <section>
            <h1>Order {order.id}</h1> {/* shown on the printed page */}
            <p>Total: {euros}</p>
            <a href="https://orders.example.com">all orders</a>
        </section>
    );
}
