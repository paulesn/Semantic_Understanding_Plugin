"""Orders of the shop."""
from dataclasses import dataclass


@dataclass
class Order:
    """An order that was placed but not paid.

    Paid orders are kept in the archive.
    """

    number: str
    total: int = 0

    @property
    def is_free(self) -> bool:
        return self.total == 0

    # Used by the report at the end of the month
    @staticmethod
    def parse(line: str) -> "Order":
        number, total = line.split(";")
        return Order(number, int(total))


@app.route("/orders")
@login_required
async def list_orders(request, limit=50):
    """Lists the open orders of the current user."""
    # @step(io): Read the file
    # It is written by the import every night.
    with open(PATH) as file:
        lines = file.readlines()
    # @end
    try:
        orders = [
            Order.parse(line)
            for line in lines[:limit]
        ]
    except ValueError as error:
        return {
            "error": str(error),
        }
    return {"orders": orders}
