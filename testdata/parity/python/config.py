# Settings of the web server, overridden per environment.
# See the deployment guide.
SETTINGS: dict[str, object] = {
    "host": "localhost",
    "color": "#ff8800",  # brand color
    "paths": {
        "static": "/static",
        "media": "/media",
        "uploads": "/uploads",
    },
}

urlpatterns = [
    path("", views.index),
    path("orders/", views.orders),
    path("orders/<int:pk>/", views.order),
]

SMALL = {
    "a": 1,
    "b": 2,
}

BANNER = """
# This is not a comment
# @step: Nor is this a step
# @end
"""
EMPTY = '''
# Not a description either'''
for handler in (
    "console", "file",
):
    register(handler)

defaults, overrides = [
    {"debug": False},
    {},
    # Reserved
    None,
][:2]


class Client:
    def __init__(self):
        self.headers = self.default_headers = {
            "Accept": "application/json",
            "User-Agent": 'client/1.0 (#42)',
            "X-Region": "eu",
        }
        # Slow clients are retried with a longer pause
        self.on_timeout = lambda attempt, *args: (
            2 ** attempt
        )
        self.schedule(delay=1, callback=lambda: self.send(
            self.headers,
        ))
