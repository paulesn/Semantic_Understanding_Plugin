/** `Wrapped` is this class as a formatter could have written it, except for a lost space in a string. */
class Compact {
    /** Creates the user. */
    User create(Api api, User user) {
        String[] roles = {"reader", "writer"};
        return api.post("/users", user.name(), user.mail(), roles, new Options(true, 3));
    }

    /** Text blocks keep their inner indentation. */
    String query() {
        return """
            select *
              from users
            """;
    }

    /** Spaces in a string matter. */
    String greeting() {
        return "Hello,  world";
    }
}

class Wrapped {

    /** Creates the user. */
    User create( Api api,
                 User user )
    {
        // Every user can write
        String[] roles = {
            "reader",
            "writer", // since 2.0
        };

        return api.post(
            "/users",
            user.name(),
            user.mail(),
            roles,
            new Options(/* retry */ true, 3)
        ); // may fail
    }

    /** Text blocks keep their inner indentation. */
    String query() {
        return """
                select *
                  from users
                """;
    }

    /** Spaces in a string matter. */
    String greeting() {
        return "Hello, world";
    }
}
