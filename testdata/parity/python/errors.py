def load(path):
    # A missing file is fine, a broken one is not
    try:
        text = path.read_text()
        # Nothing read yet
    # First start
    except FileNotFoundError:
        return {}
    except (UnicodeDecodeError, PermissionError) as error:
        raise ConfigError(path) from error
    except ConfigError: raise
    except:
        log.exception("Cannot read %s", path)
        raise
    else:
        log.debug("Loaded %s", path)
        return parse(text)
    finally:
        # Release the handle early
        path.close()


def transfer(source, target, amount):
    lock.acquire()
    try:
        source.withdraw(amount)
        try:
            target.deposit(amount)
        except (
            InsufficientFunds,
            AccountClosed,  # since 2.0
        ):
            source.deposit(amount)
            raise
    finally:
        lock.release()


async def supervise(tasks):
    try:
        await run_all(tasks)
    except* TimeoutError as group:
        report(group.exceptions)
    except* OSError:
        pass

    try: cleanup()
    except OSError: pass
