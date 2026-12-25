package com.example.exits;

class Validator {

    void check(Input input) throws ValidationException, IOException {
        if (input == null) throw new NullPointerException("input");
        if (input.isEmpty()) throw new ValidationException("empty");
        if (input.isBroken()) throw new java.io.UncheckedIOException(input.cause());
        if (input.isHuge()) throw new OutOfMemoryError();
        if (input.isLocked()) throw input.lockFailure();
        return;
    }

    Order find(long id) {
        for (Order order : orders) {
            // return early
            if (order.id() == id) return order;
        }
        throw new OrderNotFoundException("No order with the id " + id + " exists in this store");
    }

    int parse(String text) {
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException e) {
            throw new IllegalStateException(e);
        } finally {
            count++;
        }
    }

    Order guarded(long id) {
        try {
            if (id < 0) {
                throw new InvalidIdException(id);
            }
            return find(id);
        } catch (InvalidIdException e) {
            throw new OrderNotFoundException(e);
        }
    }

    Callable<String> task(String log) {
        return () -> {
            if (log.contains("return;")) {
                throw new TaskFailedException();
            }
            return log
                    // newest entries only
                    .strip();
        };
    }

    int classify(int code) {
        while (true) {
            switch (code) {
                case 1 -> {
                    break;
                }
                case 2 -> throw new IllegalStateException();
                default -> {
                    continue;
                }
            }
            return switch (code % 2) {
                case 0 -> 0;
                default -> {
                    yield code * 2;
                }
            };
        }
    }
}
