def first_free(rooms, nights):
    # Look for a room that is free every night
    for room in rooms:
        for night in nights:
            if room.is_taken(night):
                break
        # Free for the whole stay
        else:
            return room
    return None


def poll(queue):
    while True:
        item = queue.get()
        if item is None:
            break
        if item.is_stale: continue
        handle(item)


def drain(queue, retries):
    while retries > 0 and not queue.empty():
        retries -= 1
        queue.flush()
    else:
        queue.close()
        # Nothing is left

    for item in queue: item.discard()

    for index, (name, value) in enumerate(sorted(queue.remaining_items.items())):
        print(index, name, value)


async def follow(stream):
    async for line in stream.lines():
        if not line:
            continue
        print(line)
    else:
        print("closed")

    async for line in stream.errors(): print(line)
