package com.example.flow;

class Dispatcher {

    int dispatch(Command command, int[][] grid) {
        // Reject malformed commands early
        if (command == null || command.name().isBlank()) {
            return -1;
        } else if (command.isInternal()) {
            return 0;
        } else {
            log(command);
        }

        switch (command.code()) {
            // Both codes start the engine
            case 1:
            case 2:
                start();
                // fall through
            case 3: {
                warmUp();
                break;
            }
            case 4: stop(); break;
            default:
                ignore();
        }

        outer:
        for (int[] row : grid) {
            for (int i = 0; i < row.length; i++) {
                if (row[i] == 0) continue;
                if (row[i] < 0) {
                    continue outer;
                }
                switch (row[i]) {
                    case 99:
                        break outer;
                    default:
                        break;
                }
            }
        }

        lookup: {
            if (command.isCached()) break lookup;
            refresh();
        }
        for (;;) {
            if (poll()) break;
        }
        do {
            pause();
        } while (busy());
        while (hasNext()) {
            next();
        }
        if (isIdle()) {
            sleep();
        } else for (int[] row : grid) {
            wake(row);
        }
        return 1;
    }

    String describe(Object shape) {
        return switch (shape) {
            case Circle c when c.radius() > 100 -> {
                audit(c);
                yield "huge circle";
            }
            case Circle(var center, var radius) -> "circle";
            // Polygons share one label
            case Polygon.SQUARE, Polygon.TRIANGLE ->
                "polygon";
            case null, default -> throw new IllegalArgumentException("Unknown shape: " + shape);
        };
    }

    int legacyScore(String grade) {
        int score = switch (grade) {
            case "A":
                yield 100;
            case "B", "C":
                yield 50;
            default:
                yield 0;
        };
        return score;
    }
}
