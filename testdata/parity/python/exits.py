#!/usr/bin/env python3
import os
import sys


def walk(node):
    if node is None:
        return
    yield node.value  # pre-order
    yield from walk(node.left)
    received = yield
    # return in a comment is no exit
    print("neither does return in a string")
    return received


async def worker(queue, client):
    while True:
        job = await queue.get()
        if job is STOP: break
        if job.is_done: continue
        try:
            async with client.stream(job.url) as body, limiter:
                async for chunk in body.chunks():
                    job.write(f"{await decode(chunk)}")
            sizes = {len(part) async for part in job.parts()}
        except TimeoutError as error:
            raise JobFailed(
                job,  # shown to the user
                attempt=3,
            ) from error
        finally:
            queue.task_done()
        yield (await client.get(job.url)).json(), sizes


def main():
    if len(sys.argv) < 2:
        sys.exit("usage: exits.py FILE")
    if os.fork() == 0:
        os._exit(0)
    try:
        run()
    except KeyboardInterrupt:
        exit()
    except SystemExit:
        parser.exit(2)
        quit(1)
    raise NotImplementedError


atexit.register(lambda: (yield))
