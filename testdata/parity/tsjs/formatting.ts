// `Wrapped` is `Compact` as Prettier could have written it, except for a statement that ends too early.

namespace Compact {
    /** Creates the user. */
    export function create(api: Api, user: User): Promise<User> {
        const roles = ['reader', "it's", ...user.roles.map(role => role.name)]
        if (user.isNew) { roles.push('new') }
        return api.post('/users', user.name, { mail: user.mail, roles })
    }

    /** A line break ends the statement. */
    export function first(items: Item[]) {
        return items[0];
    }

    type Role = 'reader' | 'writer'
}

namespace Wrapped {
    /** Creates the user. */
    export function create(
        api: Api,
        user: User, // new
    ): Promise<User> {
        const roles = [
            "reader",
            "it's",
            ...user.roles.map((role) => role.name),
        ];
        /* The server
           sends a mail */
        if (user.isNew) {
            roles.push("new");
        }

        return api.post("/users", user.name, {
            mail: user.mail,
            roles,
        });
    }

    /** A line break ends the statement. */
    export function first(items: Item[]) {
        return
        items[0];
    }

    type Role =
        | "reader"
        | "writer";
}
