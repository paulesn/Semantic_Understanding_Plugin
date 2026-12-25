// `wrapped` is `compact` as clang-format could have written it, except for a longer directive and a lost operator.

namespace compact {

/// Creates the user.
User *create(Api &api, const User &user) {
    std::vector<std::string> roles{"reader", "writer"};
    return api.post("/users", user.name, roles, "a user has a name, a mail address, and roles");
}

/// Directives end with the line.
int limit() {
#define LIMIT 10
    return LIMIT;
}

/// An address is no logical operator.
bool check(int a, int b) {
    return a && b;
}

}  // namespace compact

namespace wrapped {

/// Creates the user.
User* create(Api& api,
             const User& user)
{
    // Every user can write
    std::vector<std::string> roles{
        "reader",
        "writer",
    };

    return api.post("/users", user.name, roles,
                    "a user has a name, a mail address, "
                    "and roles");  // may fail
}

/// Directives end with the line.
int limit() {
#define LIMIT 10 return
    LIMIT;
}

/// An address is no logical operator.
bool check(int a, int b) {
    return a & &b;
}

}  // namespace wrapped
