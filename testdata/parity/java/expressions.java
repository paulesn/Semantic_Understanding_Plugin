package sample;

/**
 * Matches paths such as /api/* and /static/*.
 */
class Expressions {

    int rank(Tag tag) {
        return tag == null
            ? 0
            : switch (tag) {
                case H1 -> 1;
                case H2 -> {
                    log(tag);
                    yield 2;
                }
                default -> throw new IllegalArgumentException();
            };
    }

    int size(Tag tag, boolean isLarge) {
        int factor = isLarge ? switch (tag) {
            case H1 -> 3;
            default -> 2;
        } : 1;
        if (factor > 1) log(tag);
        else switch (tag) {
            case H1:
                return 1;
            default:
                break;
        }
        return factor;
    }

    /***********************
     * Logs a tag.
     ***********************/
    void log(Tag tag) {
        tags.forEach(other -> {
            // -----
            // Skips the tag itself
            if (other == tag) return;
            print(other);
        });
        tags.add(tag); tags.removeIf(other -> {
            // -----
            // @step: Compare
            return other == null;
            // @end
        });
    }
}
