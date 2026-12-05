// Adapted from Coda 0.1.5, AGPL-3.0-or-later.
const destination = new URL(address);
if (destination.origin !== location.origin || !(destination.pathname.startsWith('/passport/web/') || destination.pathname.startsWith('/passport/safe/pack_verify_ways_data'))) throw new Error('destination');
if (!window.codaPassportToken || !window.codaPassportSourceInfo) throw new Error('security context');
destination.searchParams.set('msToken',window.codaPassportToken);
destination.searchParams.set('account_sdk_source_info',window.codaPassportSourceInfo);
window.codaPassportSignatureLength = 0;
window.codaPassportTokenLength = 0;
window.codaPassportTokenMatches = false;
return await new Promise((resolve, reject) => {
    const xhr = new XMLHttpRequest();
    window.codaActivePassportRequest = xhr;
    xhr.open(method, destination.href, true);
    xhr.withCredentials = true;
    xhr.timeout = 20000;
    for (const [name, value] of Object.entries(headers)) xhr.setRequestHeader(name, String(value));
    xhr.onload = () => resolve({status:xhr.status,text:xhr.responseText,signatureLength:window.codaPassportSignatureLength,
        msTokenLength:window.codaPassportTokenLength,browserInfoLength:window.codaPassportSourceInfo.length,sessionTokenMatches:window.codaPassportTokenMatches});
    xhr.onerror = () => reject(new Error('network'));
    xhr.onabort = () => reject(new Error('cancelled'));
    xhr.ontimeout = () => reject(new Error('timeout'));
    xhr.send(body === null ? null : body);
});
