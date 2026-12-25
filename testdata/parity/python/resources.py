def copy(source, target):
    # Both files are closed even if copying fails
    with open(source, "rb") as reader, open(target, "wb") as writer:
        while chunk := reader.read(4096):
            writer.write(chunk)


def snapshot(db, path):
    with lock:
        rows = db.rows()

    with (
        tempfile.TemporaryDirectory() as directory,
        db.transaction() as (cursor, savepoint),
        suppress(FileNotFoundError),
    ):
        cursor.dump(directory)
        savepoint.release()

    with open(path) as file: file.read()


async def download(url):
    async with aiohttp.ClientSession(timeout=TIMEOUT) as session:
        # Retries happen in the session
        async with session.get(url) as response, limiter:
            return await response.read()
