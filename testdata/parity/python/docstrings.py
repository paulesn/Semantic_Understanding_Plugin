"""Helpers for reading sensor logs.

The module docstring is not a block of its own.
"""


def average(values):
    "Return the arithmetic mean, or \"nan\"."
    return sum(values) / len(values) if values else float("nan")


def window(values, size):
    """\
    Yield overlapping windows.

    Yields:
        The next window.
    """
    for start in range(len(values) - size + 1):
        yield values[start:start + size]


# Clamp a value to the range of the sensor.
# Out-of-range values come from loose cables.
def clamp(value, low, high):
    return max(low, min(high, value))


# Not used, because the docstring wins.
def scale(value, factor):
    """Convert a raw value to SI units."""
    return value * factor


def translate(name):
    """
    Args:
        name: Sensor name.
    """
    return NAMES[name]


def describe(name):
    f"""Not a docstring: {name}"""

    return name.title()


def undocumented(value):

    # Rounded for display only
    text = round(value, 2)
    return text


class CorruptLog(Exception):
    """The log header is damaged."""


class Sensor:
    '''A single physical sensor.

    Attributes:
        name: Unique name.
        unit (str): SI unit.

    Note:
        Instances are shared between threads.
    '''

    def __init__(self, name, unit): self.name, self.unit = name, unit
