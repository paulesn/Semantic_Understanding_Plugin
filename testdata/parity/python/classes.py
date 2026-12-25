from dataclasses import dataclass, field


@dataclass(frozen=True, order=True)
class Money:
    """An amount in a currency."""

    amount: int
    currency: str = "EUR"

    def __add__(self, other: "Money") -> "Money":
        return Money(self.amount + other.amount, self.currency)

    @property
    def is_debt(self) -> bool:
        """Whether the amount is negative."""
        return self.amount < 0

    @overload
    def convert(self, rate: int) -> "Money": ...

    @staticmethod
    def zero() -> "Money": return Money(0)


class Repository[T](Generic[T], metaclass=ABCMeta):
    # Rows kept in memory
    cache_size = 128

    class Meta:
        abstract = True

        # Newest rows first
        ordering = ["-created"]

    @abstractmethod
    async def find(
        self,
        key: str,  # primary key
        *filters: Filter,
        limit: int = 10,
    ) -> list[T]:
        ...

    # Drop every cached row.
    @app.route("/cache", methods=["DELETE"])
    @app.route(
        "/cache/all",  # legacy path
        methods=["POST"],
    )
    # Only administrators
    @requires.role["admin"].check
    def clear(self):
        self.cache = {}


# Orders are immutable
# once they are paid.
@dataclass
class Order:
    lines: list = field(default_factory=list)

    def total(self): return sum(
        line.price for line in self.lines
    )

    # Hook for subclasses

VAT = 19
