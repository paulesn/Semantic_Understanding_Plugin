"""Orders of the shop."""
import json


def total(orders):
    """Total all open orders."""
    result = 0
    # @step(validation): Skip empty orders
    open_orders = [order for order in orders if order.price]
    # @end

    # @step: Add up the prices
    for order in open_orders:
        result += order.price
    # @end
    return result


class Order:
    def is_free(self):
        return self.price == 0

    def label(self):
        """Return the label printed on the parcel."""
        return f"{len(self.items)} items"
