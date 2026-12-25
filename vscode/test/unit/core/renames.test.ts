import assert from 'node:assert/strict';
import { test } from 'node:test';
import { FileRenames, renamedPath } from '../../../src/core/freshness/renames.ts';

test('renames: affect files and everything in directories', () => {
    assert.equal(renamedPath('/w/a.rs', '/w/a.rs', '/w/b.rs'), '/w/b.rs');
    assert.equal(renamedPath('/w/src/x/a.rs', '/w/src', '/w/lib'), '/w/lib/x/a.rs');
    assert.equal(renamedPath('c:\\w\\src\\a.rs', 'c:\\w\\src', 'c:\\w\\lib'), 'c:\\w\\lib\\a.rs');
    assert.equal(renamedPath('/w/src2/a.rs', '/w/src', '/w/lib'), undefined);
    assert.equal(renamedPath('/w/src', '/w/src/a.rs', '/w/b.rs'), undefined);
});

test('renames: former paths of chained renames, the latest first', () => {
    const renames = new FileRenames();
    assert.deepEqual(renames.formerPaths('/w/a.rs'), []);
    renames.rename('/w/src/a.rs', '/w/src/b.rs');
    renames.rename('/w/src', '/w/lib');
    renames.rename('/w/other', '/w/another');
    renames.rename('/w/lib/b.rs', '/w/c.rs');
    assert.deepEqual(renames.formerPaths('/w/c.rs'), ['/w/lib/b.rs', '/w/src/b.rs', '/w/src/a.rs']);
    assert.deepEqual(renames.formerPaths('/w/lib/z.rs'), ['/w/src/z.rs']);
    renames.rename('/w/c.rs', '/w/src/a.rs');
    assert.deepEqual(renames.formerPaths('/w/src/a.rs'), ['/w/c.rs', '/w/lib/b.rs', '/w/src/b.rs'], 'the path itself is none of them');
});

test('renames: files swapping their names keep their own history', () => {
    const renames = new FileRenames();
    renames.rename('/w/a.rs', '/w/tmp.rs');
    renames.rename('/w/b.rs', '/w/a.rs');
    renames.rename('/w/tmp.rs', '/w/b.rs');
    assert.deepEqual(renames.formerPaths('/w/a.rs'), ['/w/b.rs']);
    assert.deepEqual(renames.formerPaths('/w/b.rs'), ['/w/tmp.rs', '/w/a.rs']);
});

test('renames: another file at a former path has nothing to do with it', () => {
    const renames = new FileRenames();
    renames.rename('/w/a.rs', '/w/b.rs');
    renames.rename('/w/b.rs', '/w/c.rs');
    assert.deepEqual(renames.formerPaths('/w/b.rs'), [], 'its file has left');
    assert.deepEqual(renames.formerPaths('/w/a.rs'), []);

    renames.forget('/w/unrelated.rs');
    renames.forget('/w/c.rs');
    assert.deepEqual(renames.formerPaths('/w/c.rs'), [], 'its file was deleted');
    renames.rename('/w/c.rs', '/w/d.rs');
    assert.deepEqual(renames.formerPaths('/w/d.rs'), ['/w/c.rs']);

    renames.rename('/w/x.rs', '/w/dir/y.rs');
    renames.rename('/w/dir/y.rs', '/w/kept.rs');
    renames.rename('/w/x2.rs', '/w/dir/z.rs');
    renames.forget('/w/dir');
    assert.deepEqual(renames.formerPaths('/w/dir/z.rs'), []);
    assert.deepEqual(renames.formerPaths('/w/kept.rs'), ['/w/dir/y.rs', '/w/x.rs'], 'moved away before the directory was deleted');
});
