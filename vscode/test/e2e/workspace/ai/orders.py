import json


def load(path):
    with open(path) as file:
        rows = json.load(file)
    return [row for row in rows if row["price"]]


def total(rows):
    """Add up all prices."""
    return sum(row["price"] for row in rows)
