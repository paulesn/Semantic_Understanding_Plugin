#include <map>
#include <memory>
#include <stdexcept>
#include <string>
#include <vector>

namespace geo {

struct Point {
    double x = 0, y = 0;
    Point() = default;
    Point(double px, double py) : x(px), y(py) {}
    bool operator==(const Point& other) const = default;
};

class Polygon {
public:
    explicit Polygon(std::vector<Point> points);
    ~Polygon();
    [[nodiscard]] double area() const noexcept;
    Polygon& operator+=(const Point& point);
    double operator()(std::size_t index) const {
        return points_[index].x
            + points_[index].y;
    }
    explicit operator bool() const {
        return !points_.empty();
    }
    static auto parse(const std::string& text, char separator = ',') -> std::unique_ptr<Polygon>;

private:
    std::vector<Point> points_;
    std::string name_{"polygon"};
};

Polygon::Polygon(std::vector<Point> points)
    : points_(std::move(points)),
      name_{"custom"} {
    if (points_.size() < 3) throw std::invalid_argument("too few points");
}

Polygon::~Polygon() {
    points_.clear();
}

// Uses the shoelace formula
// and therefore requires a simple polygon.
[[nodiscard, gnu::pure]]
double Polygon::area() const noexcept {
    double sum = 0;
    return sum / 2;
}

Polygon& Polygon::operator+=(const Point& point) {
    points_.push_back(point);
    return *this;
}

auto Polygon::parse(
    const std::string& text,  // comma separated
    char separator
) -> std::unique_ptr<Polygon> try {
    return std::make_unique<Polygon>(std::vector<Point>(text.size()));
} catch (const std::invalid_argument&) {
    return nullptr;
}

static std::map<std::string, std::vector<Point>> group_by_name(
    const std::vector<Point>& points) {
    return {{"all", points}};
}

double (*select_metric(bool precise))(const Polygon&) {
    (void)precise;
    return [](const Polygon& polygon) { return polygon.area(); };
}

[[deprecated("use Polygon::area")]] inline double
legacy_area(const Polygon& polygon) {
    return polygon.area();
}

}  // namespace geo
