from typing import overload

class Vector:
    x: float
    y: float

    @overload
    def scale(self, factor: float) -> Vector: ...
    @overload
    def scale(self, factor: Vector) -> Vector: ...

    def rotate(
        self,
        angle: float,
    ) -> Vector: ...

if sys.platform == "win32":
    def handle(self) -> int: ...
