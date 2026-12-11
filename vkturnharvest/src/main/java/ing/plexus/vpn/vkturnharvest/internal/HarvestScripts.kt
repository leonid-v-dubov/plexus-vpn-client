package ing.plexus.vpn.vkturnharvest.internal

internal object HarvestScripts {
    fun hook(bridgeName: String, token: String): String = """
(function() {
'use strict';
if (window.__plexusVkTurnHookInstalled) { return; }
window.__plexusVkTurnHookInstalled = true;
var bridgeName = __PLEXUS_BRIDGE_NAME__;
var expectedToken = __PLEXUS_TOKEN__;
function post(obj) {
    try {
        var bridge = window[bridgeName];
        if (bridge) {
            obj.token = expectedToken;
            if (bridge.postMessage) { bridge.postMessage(JSON.stringify(obj)); }
            else if (bridge.onMessage) { bridge.onMessage(JSON.stringify(obj)); }
        }
    } catch (ignored) {}
}
post({type: 'stage', stage: 'webapp-document-start'});
function endpointStage(url, requestBody) {
    var u = String(url || '');
    var b = String(requestBody || '');
    if (u.indexOf('rapi/auth/guest') !== -1) { return 'auth-guest'; }
    if (u.indexOf('wim/aim/startSession') !== -1) { return 'wim-start-session'; }
    if (u.indexOf('rapi/okcalls/getAuthToken') !== -1) { return 'okcalls-auth-token'; }
    if (u.indexOf('fb.do') !== -1) {
        if (b.indexOf('vchat.startConversation') !== -1) { return 'start-conversation'; }
        if (b.indexOf('auth.anonymLogin') !== -1) { return 'anonym-login'; }
        return 'fb-do';
    }
    return '';
}
function looksAntiBot(text) {
    var s = String(text || '').toLowerCase();
    return s.indexOf('captcha') !== -1 ||
        s.indexOf('smartcaptcha') !== -1 ||
        s.indexOf('challenge-platform') !== -1 ||
        s.indexOf('perimeterx') !== -1 ||
        s.indexOf('areyouahuman') !== -1;
}
function mirror(url, requestBody, status, responseBody) {
    var stage = endpointStage(url, requestBody);
    if (!stage) { return; }
    var text = typeof responseBody === 'string' ? responseBody : '';
    post({
        type: 'api',
        stage: stage,
        status: status || 0,
        body: text.slice(0, 262144)
    });
    if (looksAntiBot(text)) {
        post({type: 'antiBot', stage: stage, detail: 'challenge-response'});
    }
}
function bodyText(body) {
    if (typeof body === 'string') { return body; }
    if (body instanceof URLSearchParams) { return body.toString(); }
    return '';
}
if (window.fetch) {
    var originalFetch = window.fetch;
    window.__plexusVkTurnOriginalFetch = originalFetch.bind(window);
    window.fetch = function(input, init) {
        var url = '';
        var requestBody = '';
        try {
            url = typeof input === 'string' ? input : (input && input.url) || '';
            requestBody = init ? bodyText(init.body) : '';
        } catch (ignored) {}
        return originalFetch.apply(this, arguments).then(function(response) {
            try {
                if (endpointStage(url, requestBody)) {
                    response.clone().text().then(function(text) {
                        mirror(url, requestBody, response.status, text);
                    }, function() {});
                }
            } catch (ignored) {}
            return response;
        }, function(error) {
            if (endpointStage(url, requestBody)) {
                post({type: 'failure', stage: endpointStage(url, requestBody), kind: 'network', detail: (error && error.name) || 'fetch-error'});
            }
            throw error;
        });
    };
}
if (window.XMLHttpRequest) {
    var originalOpen = window.XMLHttpRequest.prototype.open;
    var originalSend = window.XMLHttpRequest.prototype.send;
    window.XMLHttpRequest.prototype.open = function(method, url) {
        this.__plexusVkTurnMethod = method;
        this.__plexusVkTurnUrl = url;
        return originalOpen.apply(this, arguments);
    };
    window.XMLHttpRequest.prototype.send = function(body) {
        var xhr = this;
        xhr.__plexusVkTurnRequestBody = bodyText(body);
        xhr.addEventListener('loadend', function() {
            try {
                var responseBody = '';
                if (!xhr.responseType || xhr.responseType === 'text') {
                    responseBody = xhr.responseText || '';
                } else if (typeof xhr.response === 'string') {
                    responseBody = xhr.response;
                } else if (xhr.response) {
                    responseBody = JSON.stringify(xhr.response);
                }
                mirror(xhr.__plexusVkTurnUrl, xhr.__plexusVkTurnRequestBody, xhr.status, responseBody);
            } catch (ignored) {}
        });
        xhr.addEventListener('error', function() {
            var stage = endpointStage(xhr.__plexusVkTurnUrl, xhr.__plexusVkTurnRequestBody);
            if (stage) {
                post({type: 'failure', stage: stage, kind: 'network', detail: 'xhr-error'});
            }
        });
        return originalSend.apply(this, arguments);
    };
}
function scanCaptcha() {
    try {
        var hit = document.querySelector('iframe[src*="captcha"],iframe[src*="challenge"],[id*="captcha" i],[class*="captcha" i],[data-testid*="captcha" i]');
        if (hit) {
            post({type: 'antiBot', stage: 'dom', detail: 'captcha-element'});
        }
    } catch (ignored) {}
}
document.addEventListener('DOMContentLoaded', function() {
    post({type: 'domReady'});
    scanCaptcha();
});
window.setInterval(scanCaptcha, 1000);
})();
    """.trimIndent()
        .replace("__PLEXUS_BRIDGE_NAME__", jsQuoted(bridgeName))
        .replace("__PLEXUS_TOKEN__", jsQuoted(token))

    fun chain(bridgeName: String, token: String): String = """
(function() {
'use strict';
if (window.__plexusVkTurnChainStarted) { return; }
window.__plexusVkTurnChainStarted = true;
var bridgeName = __PLEXUS_BRIDGE_NAME__;
var expectedToken = __PLEXUS_TOKEN__;
var STAGE_TIMEOUT_MS = 9000;
var OK_APP_KEY = 'CIAPPDKGDIHBABABA';
var CAPS = '094613584C7F11D18222444553540000,0946135C4C7F11D18222444553540000,0946135b4c7f11d18222444553540000,0946135E4C7F11D18222444553540000';
function post(obj) {
    try {
        var bridge = window[bridgeName];
        if (bridge) {
            obj.token = expectedToken;
            if (bridge.postMessage) { bridge.postMessage(JSON.stringify(obj)); }
            else if (bridge.onMessage) { bridge.onMessage(JSON.stringify(obj)); }
        }
    } catch (ignored) {}
}
post({type: 'stage', stage: 'chain-script-start'});
function uuid() {
    if (window.crypto && window.crypto.randomUUID) { return window.crypto.randomUUID(); }
    var out = '';
    for (var i = 0; i < 32; i += 1) {
        out += Math.floor(Math.random() * 16).toString(16);
    }
    return out.slice(0, 8) + '-' + out.slice(8, 12) + '-' + out.slice(12, 16) + '-' + out.slice(16, 20) + '-' + out.slice(20);
}
function hex32() { return uuid().replace(/-/g, ''); }
function error(kind, stage, detail) {
    return {harvestError: true, kind: kind, stage: stage, detail: detail};
}
function looksAntiBot(text) {
    var s = String(text || '').toLowerCase();
    return s.indexOf('captcha') !== -1 ||
        s.indexOf('smartcaptcha') !== -1 ||
        s.indexOf('challenge-platform') !== -1 ||
        s.indexOf('perimeterx') !== -1 ||
        s.indexOf('areyouahuman') !== -1;
}
function apiError(stage, text) {
    if (looksAntiBot(text)) { return error('antibot', stage, 'challenge-response'); }
    var code = 'unknown';
    try {
        var parsed = JSON.parse(text);
        if (parsed && parsed.status && parsed.status.code !== undefined) { code = String(parsed.status.code); }
        else if (parsed && parsed.error_code !== undefined) { code = String(parsed.error_code); }
    } catch (ignored) {}
    return error('chain', stage, 'api-error-' + code);
}
function parseJson(stage, text) {
    try { return JSON.parse(text); } catch (ignored) {
        throw error('chain', stage, 'malformed-json length=' + String(text || '').length);
    }
}
function requireField(stage, condition, detail) {
    if (!condition) { throw error('chain', stage, detail); }
}
async function api(stage, url, options) {
    post({type: 'stage', stage: stage});
    var controller = new AbortController();
    var timer = window.setTimeout(function() {
        try { controller.abort(); } catch (ignored) {}
    }, STAGE_TIMEOUT_MS);
    var response;
    var text;
    try {
        var request = options || {};
        request.signal = controller.signal;
        if (!request.credentials) { request.credentials = 'omit'; }
        if (!request.cache) { request.cache = 'no-store'; }
        response = await window.fetch(url, request);
        text = await response.text();
    } catch (fetchError) {
        window.clearTimeout(timer);
        throw error('network', stage, (fetchError && fetchError.name) || 'fetch-error');
    }
    window.clearTimeout(timer);
    post({type: 'api', stage: stage, status: response.status, body: text.slice(0, 262144)});
    if (!response.ok) {
        throw error('network', stage, 'http-' + response.status);
    }
    if (looksAntiBot(text)) {
        throw error('antibot', stage, 'challenge-response');
    }
    return text;
}
function postJsonBody(obj) {
    return {
        method: 'POST',
        headers: {'Content-Type': 'application/json'},
        body: JSON.stringify(obj)
    };
}
function postFormBody(fields) {
    return {
        method: 'POST',
        headers: {'Content-Type': 'application/x-www-form-urlencoded'},
        body: new URLSearchParams(fields).toString()
    };
}
function allowedApiServer(apiServer) {
    try {
        var parsed = new URL(apiServer);
        return parsed.protocol === 'https:' && (parsed.hostname === 'calls.okcdn.ru' || parsed.hostname.slice(-9) === '.okcdn.ru');
    } catch (ignored) {
        return false;
    }
}
async function run() {
    var guestScope = 'calls/' + hex32().slice(0, 12);
    var guestText = await api(
        'auth-guest',
        'https://u.myteam.vmailru.net/api/v150/rapi/auth/guest?application_key=workspace&format=json',
        postJsonBody({reqId: uuid(), params: {name: 'Guest', scopes: [guestScope]}})
    );
    var guest = parseJson('auth-guest', guestText);
    if (!guest.status || guest.status.code !== 20000) { throw apiError('auth-guest', guestText); }
    requireField('auth-guest', guest.results && guest.results.token && guest.results.ts !== undefined, 'missing-guest-token');

    var startSessionText = await api(
        'wim-start-session',
        'https://u.myteam.vmailru.net/wim/aim/startSession',
        postFormBody({
            k: 'ic1zmlWFTdkiTnkL',
            view: 'online',
            clientName: 'webVKTeams',
            language: 'en-US',
            sessionTimeout: '2592000',
            assertCaps: CAPS,
            events: 'myInfo,presence,buddylist,typing,hist,webrtcMsg',
            a: guest.results.token,
            ts: String(guest.results.ts)
        })
    );
    var startSession = parseJson('wim-start-session', startSessionText);
    requireField('wim-start-session', startSession.response && startSession.response.statusCode === 200, 'wim-status-not-200');
    requireField('wim-start-session', startSession.response.data && startSession.response.data.aimsid, 'missing-aimsid');

    var callTokenText = await api(
        'okcalls-auth-token',
        'https://u.myteam.vmailru.net/api/v150/rapi/okcalls/getAuthToken?application_key=workspace&format=json',
        postJsonBody({reqId: uuid(), aimsid: startSession.response.data.aimsid})
    );
    var callTokenAnswer = parseJson('okcalls-auth-token', callTokenText);
    if (!callTokenAnswer.status || callTokenAnswer.status.code !== 20000) { throw apiError('okcalls-auth-token', callTokenText); }
    requireField('okcalls-auth-token', callTokenAnswer.results && callTokenAnswer.results.token && callTokenAnswer.results.apiServer, 'missing-call-token');
    requireField('okcalls-auth-token', allowedApiServer(callTokenAnswer.results.apiServer), 'unexpected-api-server');

    var endpointBase = String(callTokenAnswer.results.apiServer);
    while (endpointBase.slice(-1) === '/') { endpointBase = endpointBase.slice(0, -1); }
    var endpoint = endpointBase + '/fb.do';
    var sessionData = JSON.stringify({
        auth_token: callTokenAnswer.results.token,
        device_id: hex32(),
        version: 3,
        client_version: 1.1,
        client_type: 'SDK_JS'
    });
    var anonymLoginText = await api(
        'anonym-login',
        endpoint,
        postFormBody({
            method: 'auth.anonymLogin',
            format: 'JSON',
            application_key: OK_APP_KEY,
            session_data: sessionData
        })
    );
    var anonymLogin = parseJson('anonym-login', anonymLoginText);
    requireField('anonym-login', anonymLogin.session_key, 'missing-session-key');

    var conversationId = 'wv-' + hex32().slice(0, 16);
    var startConversationText = await api(
        'start-conversation',
        endpoint,
        postFormBody({
            method: 'vchat.startConversation',
            format: 'JSON',
            application_key: OK_APP_KEY,
            session_key: anonymLogin.session_key,
            anonymToken: callTokenAnswer.results.token,
            conversationId: conversationId,
            isVideo: 'false',
            protocolVersion: '6',
            createJoinLink: 'true'
        })
    );
    var startConversation = parseJson('start-conversation', startConversationText);
    if (startConversation.error_code !== undefined) { throw apiError('start-conversation', startConversationText); }
    requireField('start-conversation', startConversation.turn_server, 'missing-turn-server');
    window.setTimeout(function() {
        post({type: 'complete', stage: 'start-conversation'});
    }, 0);
}
run().catch(function(caught) {
    if (caught && caught.harvestError) {
        if (caught.kind === 'antibot') {
            post({type: 'antiBot', stage: caught.stage || 'unknown', detail: caught.detail || 'challenge-detected'});
        } else {
            post({type: 'failure', stage: caught.stage || 'unknown', kind: caught.kind || 'chain', detail: caught.detail || 'unspecified'});
        }
    } else {
        post({type: 'failure', stage: 'chain', kind: 'chain', detail: 'unexpected-script-error'});
    }
});
})();
    """.trimIndent()
        .replace("__PLEXUS_BRIDGE_NAME__", jsQuoted(bridgeName))
        .replace("__PLEXUS_TOKEN__", jsQuoted(token))

    private fun jsQuoted(value: String): String {
        require(value.all { char -> char.isLetterOrDigit() || char == '-' }) {
            "bridge coordinates must stay alphanumeric"
        }
        return "'" + value + "'"
    }
}
