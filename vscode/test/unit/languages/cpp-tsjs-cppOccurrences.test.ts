import assert from 'node:assert/strict';
import { test } from 'node:test';
import { cpp } from '../../../src/languages/cpp.ts';
import { ParsedSource } from '../../../src/core/source.ts';
import { linesOf } from '../textSupport.ts';

const SOURCE = new ParsedSource(
    linesOf(`
        #define LIMIT 10 // LIMIT
        int count = LIMIT;
        struct Config { int size; };

        int first(const Config& config, int count) {
            // count
            int size = config.size + count, total{0};
            for (auto& [key, value] : entries) {
                total += value * size;
            }
            auto add = [&, step = 2](int amount) { total += amount * step; };
            if (count > LIMIT) goto done;
            std::vector<Config*> items;
            use(items, "count");
        done:
            return total * count;
        }

        int second(Config* config) {
            return config->size * count + first(*config, this->count);
        }
    `).join('\n'),
);

function find(source: ParsedSource, offset: number) {
    const found = cpp.findRelatedOccurrences?.(source, offset);
    assert.ok(found);
    return found;
}

/** Lines on which the name at the `occurrence`-th mention of `name` in the text is found again. */
function lines(name: string, occurrence: number): number[] {
    const mention = [...SOURCE.text.matchAll(new RegExp(`\\b${name}\\b`, 'g'))][occurrence];
    assert.ok(mention);
    return find(SOURCE, mention.index).map(({ start, end }) => {
        assert.equal(SOURCE.text.slice(start, end), name);
        return SOURCE.lineAt(start);
    });
}

test('cpp: parameters and local variables are limited to their function', () => {
    assert.deepEqual(lines('count', 1), [4, 6, 11, 15]);
    assert.deepEqual(lines('config', 0), [4, 6]);
    assert.deepEqual(lines('size', 1), [6, 8]);
    assert.deepEqual(lines('total', 0), [6, 8, 10, 15]);
    assert.deepEqual(lines('items', 0), [12, 13]);
});

test('cpp: bindings, captures, lambda parameters, and labels are local', () => {
    assert.deepEqual(lines('value', 0), [7, 8]);
    assert.deepEqual(lines('step', 0), [10, 10]);
    assert.deepEqual(lines('amount', 0), [10, 10]);
    assert.deepEqual(lines('done', 0), [11, 14]);
});

test('cpp: members, functions, and globals are searched in the whole file', () => {
    assert.deepEqual(lines('size', 0), [2, 6, 6, 8, 19]);
    assert.deepEqual(lines('size', 2), [2, 6, 6, 8, 19]);
    assert.deepEqual(lines('first', 0), [4, 19]);
    assert.deepEqual(lines('Config', 1), [2, 4, 12, 18]);
    assert.deepEqual(lines('count', 0), [1, 4, 6, 11, 15, 19, 19]);
    assert.deepEqual(lines('count', 7), [1, 4, 6, 11, 15, 19, 19]);
});

test('cpp: macros are found in directives', () => {
    assert.deepEqual(lines('LIMIT', 0), [0, 1, 11]);
    assert.deepEqual(lines('LIMIT', 2), [0, 1, 11]);
});

test('cpp: a product is not a declaration', () => {
    const source = new ParsedSource('void f() {\n    x = a * b;\n    y(a * b);\n    a * c = d;\n}\nint b;');
    assert.equal(find(source, source.text.indexOf('b;')).length, 3);
    assert.equal(find(source, source.text.indexOf('c =')).length, 1);
});

test('cpp: there are no occurrences of keywords, literals, and comments', () => {
    for (const text of ['int first', '// count', '10 //', '"count"', '+ count']) {
        const offset = SOURCE.text.indexOf(text) + (text.startsWith('//') ? 4 : 0);
        assert.deepEqual(find(SOURCE, offset), [], text);
    }
    assert.deepEqual(find(new ParsedSource(''), 0), []);
});

test('cpp: a caret behind the name selects it', () => {
    assert.equal(find(new ParsedSource('a = b; b'), 5).length, 2);
});
