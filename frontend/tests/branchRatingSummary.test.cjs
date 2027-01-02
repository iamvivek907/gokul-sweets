const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const ts = require('typescript');

function fixture() {
    let state = null, effect, cleanup;
    const calls = [], pending = [], exports = {};
    const react = {useState: () => [state, value => state = value], useEffect: fn => effect = fn};
    const api = {apiClient: (...args) => {
        calls.push(args);
        return new Promise((resolve, reject) => pending.push({resolve, reject}));
    }};
    vm.runInNewContext(ts.transpileModule(fs.readFileSync('hooks/useBranchRatingSummary.ts', 'utf8'), {
        compilerOptions: {module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022}
    }).outputText, {exports, AbortController, setTimeout, clearTimeout, require: path => path === 'react' ? react : api});
    return {validate: exports.publishedBranchRating, read: exports.useBranchRatingSummary,
        run: () => {cleanup = effect();}, close: () => cleanup?.(), calls, pending};
}
const rating = (average, count) => ({overallExperience: {average, count}});
const flush = () => new Promise(setImmediate);

test('only positive published aggregate counts and finite scores on the five-star scale are displayed', () => {
    const f = fixture();
    for (const data of [null, {}, rating(0, 0), rating(5, 0), rating(5, -1), rating(5, 1.5),
        rating(NaN, 1), rating(Infinity, 1), rating(5.1, 1), rating(0.9, 1),
        rating('4.8', 5), rating(4.8, '5')]) assert.equal(f.validate(data), null);
    assert.equal(f.validate(rating(4.8, 19)).average, 4.8);
    assert.equal(f.validate(rating(4.8, 19)).count, 19);
});

test('switching branches immediately hides the previous rating and ignores abandoned responses', async () => {
    const f = fixture();
    assert.equal(f.read(1), null);
    f.run();
    f.pending[0].resolve(rating(4.8, 19));
    await flush();
    assert.equal(f.read(1).count, 19);
    f.close();
    assert.equal(f.read(2), null);
    f.run();
    f.close();
    assert.equal(f.calls[1][1].signal.aborted, true);
    assert.equal(f.read(3), null);
    f.run();
    f.pending[2].resolve(rating(4.1, 7));
    await flush();
    f.pending[1].resolve(rating(5, 1));
    await flush();
    assert.equal(f.read(3).count, 7);
    assert.equal(f.read(2), null);
    f.close();
});

test('an optional review request failure does not block ordering or display a made-up score', async () => {
    const f = fixture();
    f.read(1); f.run();
    f.pending[0].reject(new Error('unavailable'));
    await flush();
    assert.equal(f.read(1), null);
    f.close();
});
