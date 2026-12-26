import json
import os
import sys

LIMIT = 10


class Store:
    """Keeps orders."""

    QUERY = """
        select *
        from orders
    """

    @login_required
    def load(self, path):
        """Reads all orders."""
        orders = []
        # Skips empty rows
        for row in open(path):
            if row:
                orders.append(json.loads(row))
            count(row)
        orders.sort()
        return orders

    def save(self, path, orders):
        with open(path, "w") as file:
            for order in orders:
                file.write(json.dumps(order))
                file.write("\n")
                count(order)
                log(order)
                flush(file)
        os.sync()


def main(paths):
    store = Store()
    # @step: Read everything
    orders = [
        order
        for path in paths
        for order in store.load(path)
    ]
    # @end
    if not orders:
        return 1
    store.save("all", orders)
    return 0


def usage():
    print("orders <path>...")
    print("Merges orders")
    sys.exit(2)


if __name__ == "__main__":
    if len(sys.argv) < 2:
        usage()
    sys.exit(main(sys.argv[1:]))
