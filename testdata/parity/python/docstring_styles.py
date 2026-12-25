def read_log(path, *, encoding="utf-8", **options):
    """Read all measurements of a log file.

    Lines that cannot be parsed are skipped,
    because sensors write garbage while booting.

    Args:
        path (Path): File to read,
            relative to the data directory.
        encoding: Text encoding of the file.
        **options: Passed on to the parser.

    Returns:
        list[float]: The measurements in file order. Empty
        if the file has no valid line.

    Raises:
        FileNotFoundError: If there is no such file.
        errors.CorruptLog: If the header is damaged.

    Example:
        >>> read_log(Path("a.log"))
    """
    return parse(path.read_text(encoding), **options)


def resample(series, rate):
    r'''
    Bring a series to a fixed rate (see \cite{nyquist}).

    Parameters
    ----------
    series : list of float
        Raw values,
        oldest first.
    rate : int, optional

    Returns
    -------
    out : list of float
        The resampled values.

    Notes
    -----
    Uses linear interpolation.
    '''
    return [interpolate(series, step) for step in range(rate)]


def connect(host, port, timeout=None):
    """
    Open a connection to a logger.

    :param host: Name or address of the logger
    :type host: str
    :param int port: TCP port,
        usually 4001
    :param timeout: Seconds to wait
    :returns: The open connection
    :rtype: Connection
    :raises OSError: if the logger is unreachable
    :meta private:
    """
    return Connection(host, port, timeout)


def export(series, target, options):
    """Write a series to a spreadsheet.

    Arguments:
        - series: The values to write.
        - target (str | Path): Where to put the file. Missing directories are created on the way, and an
            existing file is replaced without asking, which has surprised people before.

    Keyword Args:
        sheet: Name of the sheet.

    Raises:
        OSError
    """
    writer = Writer(target, **options)
    writer.write(series)


def checksum(data):
    """
    Checksum
    ========

    Detects truncated files.

    Usage
    -----
    Compare it with the last line of the file.
    """
    return sum(data) % 256
