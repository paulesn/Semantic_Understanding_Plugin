# `Wrapped` is `Compact` as Black could have written it, except for a lost tuple and a dedented line.


class Compact:
    def create(self, api, user):
        """Creates the user."""
        if user.is_new and user.name not in self.names: self.names.append(user.name)
        return api.post('/users', user.name, {'mail': user.mail, 'roles': ["reader", "it's"]})

    def nested(self):
        """Adding documentation to a nested function changes nothing around it."""

        def inner(value):
            return value + 1

        return inner

    def pair(self, first):
        """A tuple with one element is no parenthesis."""
        pair = (first,)
        return pair

    def block(self, done):
        """Indentation matters."""
        if done:
            self.stop()
            self.close()


class Wrapped:

    def create(
        self,
        api,
        user,
    ):
        """Creates the user."""
        # Names are unique
        if (
            user.is_new
            and user.name not in self.names
        ):
            self.names.append(user.name)

        return (
            api.post(
                "/users",
                user.name,  # required
                {
                    "mail": user.mail,
                    "roles": ["reader", 'it\'s'],
                },
            )
        )

    def nested(self):
        """Adding documentation to a nested function changes nothing around it."""

        def inner(value):
            """Returns the next value."""
            return value + 1

        return inner

    def pair(self, first):
        """A tuple with one element is no parenthesis."""
        pair = (first)
        return pair

    def block(self, done):
        """Indentation matters."""
        if done:
            self.stop()
        self.close()
