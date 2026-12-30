const test=require('node:test'),assert=require('node:assert/strict');
const minimatch=require('../tools/minimatch-compat');
test('legacy callable, constructor and named minimatch interfaces use the patched parser',()=>{assert.equal(minimatch('src/file.ts','**/*.ts'),true);assert.equal(minimatch('src/file.js','**/*.ts'),false);assert.equal(minimatch('.hidden','*'),false);assert.equal(minimatch('deep/file.ts','*.ts',{matchBase:true}),true);assert.equal(new minimatch.Minimatch('**/*.{js,ts}').match('src/file.ts'),true);assert.equal(minimatch.minimatch('x.js','*.js'),true);});
test('plugin helper APIs preserve defaults, filtering, brace expansion and legacy test matchers',()=>{assert.equal(minimatch.defaults({dot:true})('.hidden','*'),true);assert.deepEqual(['a.ts','b.js'].filter(minimatch.filter('*.ts')),['a.ts']);assert.deepEqual(minimatch.match(['a.ts','b.js'],'*.ts'),['a.ts']);assert.deepEqual(minimatch.braceExpand('*.{js,ts}'),['*.js','*.ts']);assert.equal(minimatch.makeRe('*.ts').test('a.ts'),true);});

test('both direct and compatibility minimatch engines use the same security-patched version', () => {
    const manifest = require('../package.json');
    const adapter = require('../tools/minimatch-compat/package.json');
    const packages = require('../package-lock.json').packages;
    const version = manifest.overrides['minimatch@>=4'];
    // GHSA-p9q2-3w37-w9wr affects minimatch 11.0.0 through 11.0.24.
    assert.match(version, /^11\.0\.\d+$/);
    assert.ok(Number(version.split('.')[2]) >= 25);
    assert.equal(adapter.dependencies['minimatch-core'], `npm:minimatch@${version}`);
    assert.equal(packages['tools/minimatch-compat'].dependencies['minimatch-core'], `npm:minimatch@${version}`);
    for (const path of [
        'node_modules/@typescript-eslint/typescript-estree/node_modules/minimatch',
        'node_modules/minimatch-core',
    ]) {
        assert.equal(packages[path].version, version);
        assert.equal(require(`../${path}/package.json`).version, version);
    }
});
