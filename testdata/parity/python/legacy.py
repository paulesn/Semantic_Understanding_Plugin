"""Code from the time of Python 2, which ends statements with semicolons."""
import sys;


def options(group):
    """Lists the options of a group."""
    for option in group.options:
        if option.hidden:
            continue;
        yield option;


def copy(source, target):
    with open(source) if isinstance(source, str) else source as reader:
        data = reader.read();
    with (
        open(target, "wb") if isinstance(target, str) else target as writer
    ):
        writer.write(data)
    with open(source) or sys.stdin as first, open(target) if target else sys.stdout:
        first.close()
    if not data:
        raise ValueError("nothing in " + source); # empty
    return True;
