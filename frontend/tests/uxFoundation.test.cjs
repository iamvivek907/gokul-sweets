const {test}=require('node:test');
const assert=require('node:assert/strict');
const fs=require('node:fs');
const path=require('node:path');
const css=fs.readFileSync(path.join(__dirname,'../components/layout/ux-foundation.css'),'utf8');
const token=name=>css.match(new RegExp('--ux-'+name+': (#[0-9a-f]{6});','i'))?.[1];
const luminance=hex=>hex.slice(1).match(/../g).map(v=>parseInt(v,16)/255).map(v=>v<=.04045?v/12.92:((v+.055)/1.055)**2.4).reduce((sum,v,i)=>sum+v*[.2126,.7152,.0722][i],0);
test('modern UI token pairs meet WCAG AA normal-text contrast',()=>{
 for(const [fg,bg] of [['surface','primary'],['surface','pressed'],['ink','surface'],['muted','surface'],['primary','selected'],['muted','disabled'],['success','surface'],['warning','surface'],['danger','surface']]){
  const a=luminance(token(fg)),b=luminance(token(bg));
  assert.ok((Math.max(a,b)+.05)/(Math.min(a,b)+.05)>=4.5,fg+' on '+bg);
 }
});
