import { createSlice } from '@reduxjs/toolkit';
import { z } from 'zod';

/** Every page of the application. */
export const routes = {
    home: '/',
    profile: '/users/:id',
    settings: '/settings',
} as const satisfies Record<string, string>;

const small = {
    a: 1,
    b: 2,
};

const columns: Column[] = [
    { key: 'id', width: 80 },
    { key: 'name', width: 200 },
    { key: 'email', width: 240 },
];

// Validated on the client and on the server
export const signUpSchema = z.object({
    email: z.string().email(),
    password: z.string().min(12),
    address: z.object({
        street: z.string(),
        city: z.string(),
        zip: z.string(),
    }),
}).strict();

export const userSlice = createSlice({
    name: 'user',
    initialState: { name: '', roles: [] },
    reducers: {
        rename(state, action) {
            state.name = action.payload;
        },
        clear: (state) => {
            state.roles = [];
        },
    },
});

export const useSettings = defineStore('settings', () => {
    const theme = ref('dark');
    const locale = ref('en');
    return { theme, locale };
});

const [filters, setFilters] = useState({
    search: '',
    status: 'open',
    page: 1,
});

export const users = pgTable('users', {
    id: serial('id').primaryKey(),
    name: text('name'),
    email: text('email'),
});

const STATUS = Object.freeze({
    OPEN: 'open',
    CLOSED: 'closed',
    ARCHIVED: 'archived',
});

const response = await client.send({
    subject: 'Hello',
    body: 'World',
    to: 'team',
});

export default defineConfig({
    test: { globals: true },
    build: {
        sourcemap: true,
    },
});
