const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const test = require('node:test');
const ts = require('typescript');
const vm = require('node:vm');

const source = fs.readFileSync(path.join(__dirname, '../lib/entryIntent.ts'), 'utf8');
const compiled = ts.transpileModule(source, {
    compilerOptions: {module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022}
}).outputText;
const entry = {};
vm.runInNewContext(compiled, {exports: entry});

test('the enabled entrance appears for each new home opening and advances after a choice', () => {
    assert.equal(entry.shouldShowIntentGateway(false, false), false);
    assert.equal(entry.shouldShowIntentGateway(true, false), true);
    assert.equal(entry.shouldShowIntentGateway(true, true), false);
    assert.equal(entry.shouldShowIntentGateway(true, false), true);
});

test('the home route keeps the entrance when the gateway is enabled', () => {
    const home = fs.readFileSync(path.join(__dirname, '../components/menu/HomeEntry.tsx'), 'utf8');
    assert.match(home, /shouldShowIntentGateway\(features\.preHomeIntentGateway, false\)/);
    assert.doesNotMatch(home, /hasChosenEntryIntent|sessionStorage|Boolean\(branch\)/);
    const arrival = fs.readFileSync(path.join(__dirname, '../components/menu/EditorialArrival.tsx'), 'utf8');
    assert.match(arrival, /href="#gokul-arrival-title" aria-current="page">(?:Home|<T text="Home" \/>)<\/a>/);
});

test('direct ordering links return to the ordering home, while legacy branch navigation stays intact', () => {
    const cases = [
        [{customerHomeV2:true,preHomeIntentGateway:false,branchExperience:true}, 1, '/', 'Home'],
        [{customerHomeV2:true,preHomeIntentGateway:true,branchExperience:true}, 1, '/branches/1', 'Branch home'],
        [{branchExperience:true}, undefined, '/branches', 'All branches'],
        [{branchExperience:true}, 2, '/branches/2', 'Branch home'],
        [null, 1, '/', 'Home'],
    ];
    for(const [features,id,href,label] of cases){
        const result=entry.customerHomeDestination(features,id);
        assert.equal(result.href,href);
        assert.equal(result.label,label);
    }
});
