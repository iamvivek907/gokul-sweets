const {test}=require('node:test');
const assert=require('node:assert/strict');
const ts=require('typescript'),fs=require('node:fs'),vm=require('node:vm');
class ApiError extends Error {
    constructor(status,retryAfterMs){super('Request failed');this.status=status;this.retryAfterMs=retryAfterMs;}
}
function setup(schedule=(callback)=>queueMicrotask(callback)){
    const delays=[],exportsObject={};
    vm.runInNewContext(ts.transpileModule(fs.readFileSync('services/deliveryAvailabilityRead.ts','utf8'),
        {compilerOptions:{module:ts.ModuleKind.CommonJS}}).outputText,
    {exports:exportsObject,require:()=>({ApiError}),AbortSignal,DOMException,Date:class extends Date{static now(){return 1000000;}},
        setTimeout:(callback,ms)=>{delays.push(ms);schedule(callback);return 1;},clearTimeout:()=>{}});
    return {read:exportsObject.readDeliveryAvailability,delays};
}
test('advisory reads retry 429 and 503, honoring Retry-After',async()=>{
    const {read,delays}=setup();let attempts=0;
    const result=await read(async()=>{
        if(++attempts===1)throw new ApiError(429,2500);
        if(attempts===2)throw new ApiError(503);
        return 'available';
    },new AbortController().signal,()=>true);
    assert.equal(result,'available');
    assert.deepEqual(delays,[2500,1500]);
});
test('advisory reads never retry permanent errors or more than twice',async()=>{
    for(const [status,retryAfter,expected] of [[403,null,1],[503,30000,1],[503,null,3]]){
        const {read}=setup();let attempts=0;
        await assert.rejects(read(async()=>{attempts++;throw new ApiError(status,retryAfter);},
            new AbortController().signal,()=>true),{message:'Request failed'});
        assert.equal(attempts,expected);
    }
});
test('superseded selections cannot retry or commit late success',async()=>{
    for(const fail of [true,false]){
        const {read,delays}=setup();let current=true;
        await assert.rejects(read(async()=>{current=false;if(fail)throw new ApiError(503);return 'available';},
            new AbortController().signal,()=>current),{name:'AbortError'});
        assert.deepEqual(delays,[]);
    }
});
test('abort cancels a pending retry without starting another request',async()=>{
    let wake;const scheduled=new Promise(resolve=>{wake=resolve;});
    const {read}=setup(()=>wake());const controller=new AbortController();let attempts=0;
    const result=read(async()=>{attempts++;throw new ApiError(429);},controller.signal,()=>true);
    await scheduled;controller.abort();
    await assert.rejects(result,{name:'AbortError'});
    assert.equal(attempts,1);
});


test('menu policy honors longer Retry-After and does not retry before a retained cooldown',async()=>{
    const {read,delays}=setup();let attempts=0;
    const cooldown={notBeforeMs:0};
    const options={maxRetries:1,attemptTimeoutMs:20000,maxWaitMs:110000,cooldown};
    const signal=new AbortController().signal;
    await assert.rejects(read(async()=>{attempts++;throw new ApiError(429,12000);},signal,()=>true,options));
    assert.equal(attempts,2);
    assert.deepEqual(delays,[12000]);
    assert.equal(cooldown.notBeforeMs,1012000);
    const result=await read(async()=>{attempts++;return 'available';},signal,()=>true,options);
    assert.equal(result,'available');
    assert.equal(delays[1],12000);
    assert.equal(attempts,3);
});
