/** Loads everything the dashboard shows. */
export async function loadDashboard(userId: string) {
    // Independent requests run in parallel
    const [user, posts] = await Promise.all([
        api.users.get(userId),
        api.posts.list({ author: userId }),
    ]);

    const results = await Promise.allSettled(
        posts.map(async (post) => {
            await warmUp(post);
        }),
    );

    // Newest unread posts first
    const unread = Object.entries(posts)
        .filter(([, post]) => !post.read)
        .map(([, post]) => ({
            ...post,
            age: Date.now() - post.createdAt,
        }))
        .sort((a, b) => a.age - b.age);

    const total = posts
        .map((post) => post.likes).reduce((sum, likes) => sum + likes, 0);

    return { user, unread, results, total };
}

export function save(draft: Draft): Promise<void> {
    return fetch('/api/drafts', {
        method: 'POST',
        body: JSON.stringify(draft),
    })
        .then((response) => {
            if (!response.ok) throw new HttpError(response.status);
            return response.json();
        })
        // Offline: keep the draft for later
        .catch((error) => {
            queue.push(draft);
        })
        .finally(() => spinner.stop());
}

const ready = import('./setup').then((module) => {
    module.run();
});

export const wait = (ms: number) =>
    new Promise<void>((resolve) => {
        setTimeout(resolve, ms);
    });

const query = db
    .select()
    .from('users')
    .where('id', 1);
