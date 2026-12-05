// Adapted from Coda 0.1.5, AGPL-3.0-or-later.
window.codaVerificationCancelled=false;
window.codaVerifyStage='origin';
// The host is api.qishui.com's bare 404 page: no viewport (iOS renders it
// 980px wide and scales the mobile component down) and no charset.
const setMeta = (selector, create) => { document.head.querySelectorAll(selector).forEach(n=>n.remove()); document.head.prepend(create()); };
setMeta('meta[name="viewport"]', () => Object.assign(document.createElement('meta'), {name:'viewport', content:'width=device-width,initial-scale=1,viewport-fit=cover'}));
setMeta('meta[charset]', () => { const m = document.createElement('meta'); m.setAttribute('charset','utf-8'); return m; });
if (!document.getElementById('coda-verify-style')) {
    const style = document.createElement('style');
    style.id = 'coda-verify-style';
    style.textContent = 'html,body{margin:0;padding:0;width:100%;height:100%;}';
    document.head.appendChild(style);
}
const resource = new URL(decision.url);
const allowed = ['qishui.com','zijieapi.com','yhgfb-cn-static.com','bytetos.com','bytegoofy.com','bytegecko.com'];
if (resource.protocol !== 'https:' || !allowed.some(h=>resource.hostname===h || resource.hostname.endsWith('.'+h))) throw new Error('verification origin');
const load = address => new Promise((resolve,reject)=>{
    const script = document.createElement('script');
    // The host page has no declared encoding (Chinese systems decode it as
    // GB18030) and the component is served without a charset: force UTF-8.
    script.charset='utf-8';
    // Served with Access-Control-Allow-Origin: *, so errors stay readable.
    script.crossOrigin='anonymous';
    script.src=address;
    const timeout=setTimeout(()=>reject(new Error('component timeout')),15000);
    script.onload=()=>{clearTimeout(timeout);resolve();};
    script.onerror=()=>{clearTimeout(timeout);reject(new Error('component unavailable'));};
    document.head.appendChild(script);
});
window.codaVerifyStage='react';
if (!window.React || !window.ReactDOM) throw new Error('react unavailable');
window.ucSecondVerifyReact=window.React;
window.ucSecondVerifyReactDom=window.ReactDOM;
let event={};
if (typeof decision.event_params==='string') {try{event=JSON.parse(decision.event_params);}catch(_){}}
else if (decision.event_params && typeof decision.event_params==='object') event=decision.event_params;
resource.searchParams.set('aid','386088');
resource.searchParams.set('verify_reason',String(event.verify_reason||''));
resource.searchParams.set('verify_scene',String(event.verify_scene||''));
window.$$account_verify_portrait_id=String(decision.verify_portrait_id||'');
window.codaVerifyStage='component-load';
if (typeof window.ucWebSecondVerify!=='function') await load(resource.href);
window.codaVerifyStage='component-export';
if (typeof window.ucWebSecondVerify!=='function') throw new Error('verification unavailable');
window.codaVerifyStage='component-run';
if (window.codaVerificationCancelled) return {status:false};
document.body.replaceChildren();
return await new Promise(resolve=>{
    let finished=false;
    const timer=setTimeout(()=>finish({status:false}),600000);
    const finish=result=>{
        if(finished)return;
        finished=true;clearTimeout(timer);window.codaCancelVerification=null;
        resolve({status:result?.status===true});
    };
    window.codaCancelVerification=()=>finish({status:false});
    window.ucWebSecondVerify({
        ...decision,aid:386088,isNewVerifyUI:true,event_params:event,generalParams:general,
        verifyFinishCallback:finish,
        newSecondVerifyWebOptions:{host:'https://api.qishui.com',verifyAppName:'汽水音乐移动端'},
        newSecondVerificationCall:{reportAppLog:()=>{}},
        fun:decision.verify_from==='verify_center'?'verify_center':'verify',uc_account_verify_version:'1.0.29',
        monitorTime:{startTime:Date.now(),fetchEndTime:Date.now(),scriptLoadStartTime:0,scriptLoadEndTime:Date.now(),renderStartTime:Date.now()}
    });
});
