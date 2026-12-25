/* Buffer pool in the style of older C code. */
#include <stdio.h>
#include <stdlib.h>

#define list_for_each(pos, head) \
    for (pos = (head)->next; pos != (head); pos = pos->next)

typedef struct buffer {
    struct buffer *next;
    unsigned char *data;
    size_t size;
} buffer_t;

struct pool_ops {
    int (*open)(const char *path, int flags);
    void (*close)(buffer_t *buffer);
};

enum state { IDLE, BUSY };

/* Allocates a buffer of the given size.
 * Returns NULL when memory is exhausted. */
static struct buffer *
buffer_new(size_t size)
{
    struct buffer *result = calloc(1, sizeof *result);
    if (!result)
        goto fail;
    result->data = malloc(size);
    if (!result->data) {
        goto fail_data;
    }
    return result;

fail_data:
    free(result);
fail:
    return NULL;
}

static const struct pool_ops default_ops = {
    .open = NULL,
    .close = NULL,
};

int pool_scan(buffer_t *head, enum state state)
{
    buffer_t *pos;
    int class = 0, new = 0;

    list_for_each(pos, head) {
        if (pos->size == 0)
            break;
        class += pos->size > 4096 ? 2 : 1;
    }
    switch (state) {
    case IDLE:
        return class;
    case BUSY:
        new = class * 2;
        break;
    }
    while (new --> 0)
        fputc('.', stderr);
    return default_ops.open ? 1 : 0;
}
