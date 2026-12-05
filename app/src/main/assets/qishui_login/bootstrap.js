// Adapted from Coda 0.1.5, AGPL-3.0-or-later.
if (location.origin !== 'https://api.qishui.com') throw new Error('origin');
if (!/^[A-Za-z0-9_-]{118}==$/.test(securitySeed)) throw new Error('security context');
localStorage.setItem('xmst', securitySeed);
localStorage.setItem('xmsty', securitySeed);
window.codaPassportToken = securitySeed;
let estimate = {};
try { estimate = await navigator.storage.estimate(); } catch (_) {}
let storageSize = 0;
for (let i = 0; i < localStorage.length; i++) storageSize += (localStorage.getItem(localStorage.key(i)) || '').length;
let permissions = [];
try {
    const permission = await navigator.permissions.query({name:'notifications'});
    permissions = [{name:'notifications',state:permission.state}];
} catch (_) {}
let graphics = {};
try {
    const canvas = document.createElement('canvas');
    const gl = canvas.getContext('webgl');
    const extension = gl?.getExtension('WEBGL_debug_renderer_info');
    if (extension) graphics = {vendor:gl.getParameter(extension.UNMASKED_VENDOR_WEBGL),renderer:gl.getParameter(extension.UNMASKED_RENDERER_WEBGL)};
} catch (_) {}
const timing = performance.getEntriesByType('navigation')[0] || {};
const context = {
    hardwareConcurrency:navigator.hardwareConcurrency, webdriver:Boolean(navigator.webdriver),
    chromedriver:typeof window.chromedriver !== 'undefined', shelldriver:typeof window.shelldriver !== 'undefined',
    plugins:navigator.plugins?.length || 0, permissions,
    innerHeight:window.innerHeight, innerWidth:window.innerWidth, outerHeight:window.outerHeight, outerWidth:window.outerWidth,
    stoargeStatus:{
        indexedDB:{idb:typeof indexedDB,open:typeof indexedDB?.open,indexedDB:typeof indexedDB,IDBKeyRange:typeof IDBKeyRange,
            openDatabase:typeof window.openDatabase,isSafari:/Safari/.test(navigator.userAgent) && !/Chrome/.test(navigator.userAgent),hasFetch:typeof fetch === 'function'},
        localStorage:{isSupportLStorage:true,size:storageSize,write:true},
        storageQuotaStatus:{usage:estimate.usage,quota:estimate.quota,isPrivate:Boolean(estimate.quota && estimate.quota < 120000000)}
    },
    webgl:graphics, notificationPermission:window.Notification?.permission || 'none',
    performance:{timeOrigin:performance.timeOrigin,usedJSHeapSize:performance.memory?.usedJSHeapSize || 'unsupport',
        navigationTiming:{decodedBodySize:timing.decodedBodySize,entryType:timing.entryType,initiatorType:timing.initiatorType,
            name:timing.name,renderBlockingStatus:timing.renderBlockingStatus,serverTiming:(timing.serverTiming||[]).map(t=>t.name).join(','),guleStart:'none',guleDuration:'none'}},
    request_host:'resources', request_pathname:'/main.asar/main.html',
    browser:{t:String(Date.now()).split('').reverse().join(''),bit_protocol:'false',bit_helper:false}
};
const bytes = new TextEncoder().encode(JSON.stringify(context));
window.codaPassportSourceInfo = Array.from(bytes,b=>(b^5).toString(16)).join('');
window.codaPassportSignatureLength = 0;
// Diagnostics: error text and resource host/path only, never query values.
window.codaVerifyErrors = [];
const codaStrip = text => String(text || '').replace(/(https?:\/\/[^\s?#"'<>]+)[?#][^\s"'<>]*/g, '$1').slice(0, 240);
const codaNote = (kind, text) => { if (window.codaVerifyErrors.length < 30) window.codaVerifyErrors.push(kind + ': ' + codaStrip(text)); };
window.addEventListener('error', event => {
    const target = event.target;
    if (target && target !== window && (target.src || target.href)) codaNote('resource', target.src || target.href);
    else codaNote('error', (event.message || '') + ' @ ' + (event.filename || '') + ':' + (event.lineno || 0));
}, true);
window.addEventListener('unhandledrejection', event => codaNote('rejection', event.reason?.message || event.reason));
const nativeConsoleError = console.error;
console.error = function(...items) {
    codaNote('console', items.map(item => item?.message || (typeof item === 'string' ? item : (() => { try { return JSON.stringify(item); } catch (_) { return String(item); } })())).join(' '));
    return nativeConsoleError.apply(this, items);
};
// The official verification component also calls auth.zijieapi.com and
// bff-pc.qishui.com, which CORS blocks from this origin. Those requests go
// through the native bridge (fixed host allowlist, same cookie jar).
const bridgeHosts = new Set(['auth.zijieapi.com','bff-pc.qishui.com']);
const bridgeTarget = address => {
    try {
        const parsed = new URL(String(address), location.href);
        return parsed.protocol === 'https:' && !parsed.username && !parsed.password && bridgeHosts.has(parsed.hostname) ? parsed.href : null;
    } catch (_) { return null; }
};
// Android polls the main frame for queued bridge operations. Subframes
// receive no native interface or account credentials.
window.codaAndroidBridge = [];
window.codaAndroidReplies = {};
let bridgeID = 0;
const bridgeSend = request => new Promise((resolve, reject) => {
    if (window.codaAndroidBridge.length >= 8) return reject(new Error('bridge busy'));
    const id = String(++bridgeID);
    let timer = setTimeout(() => {
        delete window.codaAndroidReplies[id];
        reject(new Error('bridge timeout'));
    }, 31000);
    window.codaAndroidReplies[id] = result => {
        clearTimeout(timer);
        delete window.codaAndroidReplies[id];
        if (result === null) reject(new Error('bridge failed'));
        else resolve(result);
    };
    window.codaAndroidBridge.push({id, ...request, userAgent:navigator.userAgent});
});
const nativeOpen = XMLHttpRequest.prototype.open;
const nativeSetHeader = XMLHttpRequest.prototype.setRequestHeader;
const nativeSend = XMLHttpRequest.prototype.send;
XMLHttpRequest.prototype.open = function(method, address) {
    const parsed = new URL(address, location.href);
    if (parsed.origin === location.origin && (parsed.pathname.startsWith('/passport/web/') || parsed.pathname.startsWith('/passport/safe/pack_verify_ways_data'))) {
        window.codaPassportSignatureLength = (parsed.searchParams.get('a_bogus') || '').length;
        window.codaPassportTokenLength = (parsed.searchParams.get('msToken') || '').length;
        window.codaPassportTokenMatches = parsed.searchParams.get('msToken') === window.codaPassportToken;
    }
    this.codaBridgeTarget = bridgeTarget(address);
    this.codaBridgeMethod = String(method || 'GET').toUpperCase();
    this.codaBridgeHeaders = {};
    return nativeOpen.apply(this, arguments);
};
XMLHttpRequest.prototype.setRequestHeader = function(name, value) {
    if (this.codaBridgeTarget) this.codaBridgeHeaders[String(name)] = String(value);
    return nativeSetHeader.apply(this, arguments);
};
XMLHttpRequest.prototype.send = function(body) {
    if (!this.codaBridgeTarget) return nativeSend.apply(this, arguments);
    const xhr = this;
    const define = (name, value) => { try { Object.defineProperty(xhr, name, {configurable:true, value}); } catch (_) {} };
    const emit = name => { try { xhr.dispatchEvent(new Event(name)); } catch (_) {} };
    bridgeSend({method:xhr.codaBridgeMethod, url:xhr.codaBridgeTarget, headers:xhr.codaBridgeHeaders, body:body == null ? null : String(body)}).then(response => {
        const text = String(response.body || '');
        let parsed = text;
        if (xhr.responseType === 'json') { try { parsed = JSON.parse(text); } catch (_) { parsed = null; } }
        const headers = String(response.headers || '');
        define('status', Number(response.status) || 0);
        define('statusText', '');
        define('responseText', text);
        define('response', parsed);
        define('responseURL', String(response.url || xhr.codaBridgeTarget));
        define('readyState', 4);
        xhr.getAllResponseHeaders = () => headers;
        xhr.getResponseHeader = name => {
            const wanted = String(name || '').toLowerCase();
            const line = headers.split(/\r?\n/).find(item => item.toLowerCase().startsWith(wanted + ':'));
            return line ? line.slice(line.indexOf(':') + 1).trim() : null;
        };
        emit('readystatechange'); emit('load'); emit('loadend');
    }).catch(() => {
        define('status', 0);
        define('readyState', 4);
        emit('readystatechange'); emit('error'); emit('loadend');
    });
};
const nativeFetch = window.fetch;
window.fetch = function(input, init) {
    const address = typeof input === 'string' || input instanceof URL ? String(input) : input?.url;
    const target = bridgeTarget(address);
    if (!target) return nativeFetch.apply(this, arguments);
    const request = new Request(input, init);
    const method = request.method.toUpperCase();
    return (method === 'GET' || method === 'HEAD' ? Promise.resolve(null) : request.text()).then(body =>
        bridgeSend({method, url:target, headers:Object.fromEntries(request.headers.entries()), body})
    ).then(response => {
        const status = Number(response.status) || 0;
        if (status < 200 || status > 599) throw new TypeError('Failed to fetch');
        const headers = new Headers();
        for (const line of String(response.headers || '').split(/\r?\n/)) {
            const index = line.indexOf(':');
            if (index > 0) { try { headers.append(line.slice(0, index).trim(), line.slice(index + 1).trim()); } catch (_) {} }
        }
        const empty = [101, 204, 205, 304].includes(status) || method === 'HEAD';
        return new Response(empty ? null : String(response.body || ''), {status, headers});
    }, () => { throw new TypeError('Failed to fetch'); });
};
await new Promise((resolve, reject) => {
    const script = document.createElement('script');
    script.charset = 'utf-8';
    const timeout = setTimeout(() => reject(new Error('sdk timeout')), 15000);
    script.src = 'https://lf-headquarters-speed.yhgfb-cn-static.com/obj/rc-client-security/web/stable/1.0.0.41/bdms.js';
    script.onload = () => { clearTimeout(timeout); resolve(); };
    script.onerror = () => { clearTimeout(timeout); reject(new Error('sdk unavailable')); };
    document.head.appendChild(script);
});
if (typeof window.bdms?.init !== 'function') throw new Error('sdk unavailable');
await window.bdms.init({aid: 386088, paths: ['/passport']});
return true;
