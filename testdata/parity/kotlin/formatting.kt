// `Wrapped` is `Compact` as ktlint could have written it, except for a statement that ends too early.

object Compact {
    /** Creates the user. */
    fun create(api: Api, user: User): User {
        val roles = listOf("reader", "writer"); check(roles.isNotEmpty())
        return when (api.version) { 1, 2 -> api.post("/users", user.name, roles); else -> api.put(user) }
    }

    /** The indentation of a trimmed text does not matter. */
    fun query() =
        """
        select *
          from users
        """.trimIndent()

    /** A line break ends the first statement. */
    fun total(net: Int, tax: Int): Int {
        val total = net + tax
        return total
    }
}

object Wrapped {
    /** Creates the user. */
    fun create(
        api: Api,
        user: User, // new
    ): User {
        val roles =
            listOf(
                "reader",
                "writer",
            )
        check(roles.isNotEmpty())

        return when (api.version) {
            1,
            2,
            -> api.post("/users", user.name, roles)
            else -> api.put(user)
        }
    }

    /** The indentation of a trimmed text does not matter. */
    fun query() =
        """
            select *
              from users
        """.trimIndent()

    /** A line break ends the first statement. */
    fun total(net: Int, tax: Int): Int {
        val total = net
        + tax
        return total
    }
}
