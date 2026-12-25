"""Reads a temperature sensor."""

LIMIT = 85  # degrees Celsius

def read(bus):
    raw = bus.read(0x48)  # address of the sensor
    value = raw * 0.0625  # resolution of 12 bits
    # Values below zero are sent as two's complement
    if raw > 2047:
        value -= 256
    return value


def is_hot(bus):
    return read(bus) > LIMIT  # noqa
