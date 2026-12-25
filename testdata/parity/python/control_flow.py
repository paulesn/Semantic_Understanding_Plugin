import sys


def classify(event, strict=False):
    """Map an event to the queue handling it."""
    # Heartbeats never reach a queue
    if event.kind == "heartbeat":
        return None
    elif event.priority > 8:
        # Wake somebody up
        return "urgent"
    # Everything else can wait
    else:
        if strict and event.source not in KNOWN_SOURCES:
            raise UnknownSource(event.source)
        return "normal"


def dispatch(message):
    # Route by shape
    match message.payload:
        case {"type": "click", "x": x, "y": y}:
            click(x, y)
        case [first, *rest] if len(rest) > MAX_BATCH_SIZE and not first.is_empty:
            split(message)
        # Moves are throttled
        case Move(dx=0) | Move(dy=0):
            throttle()
            move(message)
        case str() as text: log(text)
        case _:
            pass

    if (
        message.is_reply  # answered already
        and not message.is_forwarded
    ):
        archive(message)

    if message.sender == "admin" and \
            message.urgent:
        notify(message)

    if message.closed: return
    if DEBUG: print(message)
    else:
        count(message)


if sys.version_info >= (3, 11):
    import tomllib
else:
    import tomli as tomllib

if __name__ == "__main__":
    dispatch(sys.argv)
    # Reached only without an error
