#!/usr/bin/env node
// End-to-end relay test. Spawns the server with a temp whitelist
// and drives it through several scenarios as both browser and phone.
'use strict';

const { spawn } = require('child_process');
const crypto = require('crypto');
const fs = require('fs');
const path = require('path');
const os = require('os');
const WebSocket = require('ws');

const PORT = 18559;
const URL = `ws://127.0.0.1:${PORT}/relay`;

const tmpWhitelist = path.join(os.tmpdir(), `relay-allowed-${process.pid}.txt`);
fs.writeFileSync(tmpWhitelist, 'example.com\nalice@strict.org\n');
const tmpPinned = path.join(os.tmpdir(), `relay-pinned-${process.pid}.json`);

const server = spawn(process.execPath, [path.join(__dirname, '..', 'server.js')], {
    env: { ...process.env, PORT: String(PORT), ALLOWED_FILE: tmpWhitelist,
           PINNED_FILE: tmpPinned, RECONNECT_GRACE_MS: '400' },
    stdio: ['ignore', 'pipe', 'pipe'],
});
server.stdout.on('data', d => process.stdout.write('[srv] ' + d));
server.stderr.on('data', d => process.stderr.write('[srv!] ' + d));

const cleanup = () => {
    try { fs.unlinkSync(tmpWhitelist); } catch {}
    try { fs.unlinkSync(tmpPinned); } catch {}
    server.kill('SIGTERM');
};
process.on('exit', cleanup);

const sleep = ms => new Promise(r => setTimeout(r, ms));

function open(query = '') {
    return new Promise((resolve, reject) => {
        const ws = new WebSocket(URL + query);
        const collected = [];
        ws.on('open', () => resolve({ ws, collected }));
        ws.on('error', reject);
        ws.on('message', (raw, isBinary) => {
            collected.push(isBinary ? raw : raw.toString());
        });
    });
}

async function waitFor(collected, predicate, timeoutMs = 2000) {
    const start = Date.now();
    while (Date.now() - start < timeoutMs) {
        const found = collected.find(predicate);
        if (found) return found;
        await sleep(25);
    }
    throw new Error('timeout waiting for ' + predicate.toString());
}

function parse(s) {
    try { return JSON.parse(s); } catch { return null; }
}

function makeIdentity() {
    const { publicKey, privateKey } = crypto.generateKeyPairSync('ed25519');
    const pubRaw = publicKey.export({ format: 'der', type: 'spki' }).slice(12);
    return { publicKey, privateKey, pubB64: pubRaw.toString('base64') };
}

/**
 * Consume the relay's challenge envelope and build a signed phone hello.
 * Mirrors CompanionRelayClient.sendSignedHello on the Android side.
 */
async function phoneHello(ws, collected, sid, jid, ident) {
    const challenge = await waitFor(collected, m => parse(m)?.action === 'challenge');
    const nonce = Buffer.from(parse(challenge).nonce, 'base64');
    const sig = crypto.sign(null, nonce, ident.privateKey);
    ws.send(JSON.stringify({
        role: 'phone', sid, jid,
        identityKey: ident.pubB64,
        sig: sig.toString('base64'),
    }));
}

async function browserHello(ws, sid) {
    ws.send(JSON.stringify({ role: 'browser', sid }));
}

let passed = 0;
let failed = 0;
async function test(name, fn) {
    process.stdout.write(`\n=== ${name} ===\n`);
    try {
        await fn();
        passed++;
        console.log(`PASS: ${name}`);
    } catch (e) {
        failed++;
        console.error(`FAIL: ${name}\n  ${e.stack || e}`);
    }
}

async function main() {
    await sleep(500); // give server time to listen
    const ident = makeIdentity();

    await test('happy path: browser + phone (allowed domain) bridge', async () => {
        const sid = 'sid-' + Date.now() + '-1';
        const browser = await open();
        const phone = await open();

        browser.ws.send(JSON.stringify({ role: 'browser', sid }));
        await waitFor(browser.collected, m => parse(m)?.action === 'waiting');

        await phoneHello(phone.ws, phone.collected, sid, 'alice@example.com', ident);

        await waitFor(browser.collected, m => parse(m)?.action === 'bridged');
        await waitFor(phone.collected, m => parse(m)?.action === 'bridged');

        browser.ws.send('hello-from-browser');
        await waitFor(phone.collected, m => m === 'hello-from-browser');

        phone.ws.send(Buffer.from([1,2,3,4]));
        await waitFor(browser.collected, m => Buffer.isBuffer(m) && m[0] === 1 && m[3] === 4);

        browser.ws.close();
        phone.ws.close();
    });

    await test('allowed via explicit jid line', async () => {
        const sid = 'sid-' + Date.now() + '-2';
        const browser = await open();
        const phone = await open();
        browser.ws.send(JSON.stringify({ role: 'browser', sid }));
        await phoneHello(phone.ws, phone.collected, sid, 'alice@strict.org', ident);
        await waitFor(phone.collected, m => parse(m)?.action === 'bridged');
        browser.ws.close(); phone.ws.close();
    });

    // Note: all phone-side rejections (whitelist miss, missing/bad signature,
    // identity pin mismatch, bad JID shape) collapse to a single generic
    // `hello_rejected` reason on the wire. The specific reason is in the
    // server log only — keeping it off the wire prevents an attacker from
    // enumerating the whitelist or distinguishing pinning vs signature
    // failure. These tests assert that generic reason is what's returned.
    await test('rejected: domain not allowed -> generic hello_rejected', async () => {
        const sid = 'sid-' + Date.now() + '-3';
        const phone = await open();
        phone.ws.send(JSON.stringify({ role: 'phone', sid, jid: 'mallory@evil.org' }));
        const err = await waitFor(phone.collected, m => parse(m)?.action === 'error');
        if (parse(err).reason !== 'hello_rejected') {
            throw new Error('expected hello_rejected, got ' + err);
        }
    });

    await test('rejected: jid is whitelisted, different user on same strict.org domain', async () => {
        const sid = 'sid-' + Date.now() + '-4';
        const phone = await open();
        phone.ws.send(JSON.stringify({ role: 'phone', sid, jid: 'bob@strict.org' }));
        const err = await waitFor(phone.collected, m => parse(m)?.action === 'error');
        if (parse(err).reason !== 'hello_rejected') {
            throw new Error('expected hello_rejected, got ' + err);
        }
    });

    await test('rejected: phone hello missing identityKey/sig -> hello_rejected', async () => {
        const sid = 'sid-' + Date.now() + '-noid';
        const phone = await open();
        await waitFor(phone.collected, m => parse(m)?.action === 'challenge');
        phone.ws.send(JSON.stringify({ role: 'phone', sid, jid: 'alice@example.com' }));
        const err = await waitFor(phone.collected, m => parse(m)?.action === 'error');
        if (parse(err).reason !== 'hello_rejected') throw new Error('got ' + err);
    });

    await test('rejected: phone hello with bad signature -> hello_rejected', async () => {
        const sid = 'sid-' + Date.now() + '-badsig';
        const phone = await open();
        await waitFor(phone.collected, m => parse(m)?.action === 'challenge');
        phone.ws.send(JSON.stringify({
            role: 'phone', sid, jid: 'alice@example.com',
            identityKey: ident.pubB64,
            sig: Buffer.alloc(64).toString('base64'), // 64 zero bytes — never a valid sig
        }));
        const err = await waitFor(phone.collected, m => parse(m)?.action === 'error');
        if (parse(err).reason !== 'hello_rejected') throw new Error('got ' + err);
    });

    await test('default (TOFU_ENFORCE off): rotated pin lets the connect through', async () => {
        const sid = 'sid-' + Date.now() + '-pin';
        // First connect pins sid → ident.pubB64.
        const phone1 = await open();
        await phoneHello(phone1.ws, phone1.collected, sid, 'alice@example.com', ident);
        await waitFor(phone1.collected, m => parse(m)?.action === 'waiting');
        phone1.ws.close();
        // Reconnect for the same sid with a different identity. With
        // enforcement off (the default), the relay rotates the pin and
        // accepts the new key — same `waiting` ack as a fresh sid.
        const ident2 = makeIdentity();
        const phone2 = await open();
        await phoneHello(phone2.ws, phone2.collected, sid, 'alice@example.com', ident2);
        await waitFor(phone2.collected, m => parse(m)?.action === 'waiting');
        phone2.ws.close();
    });

    await test('TOFU_ENFORCE=1: pinned key changes -> hello_rejected', async () => {
        // Spin up a separate relay process with enforcement on.
        const enforcePort = PORT + 5;
        const enforcePinned = path.join(os.tmpdir(), `relay-pinned-enforce-${process.pid}.json`);
        const enforceSrv = spawn(process.execPath, [path.join(__dirname, '..', 'server.js')], {
            env: { ...process.env, PORT: String(enforcePort), ALLOWED_FILE: tmpWhitelist,
                   PINNED_FILE: enforcePinned, RECONNECT_GRACE_MS: '400', TOFU_ENFORCE: '1' },
            stdio: ['ignore', 'pipe', 'pipe'],
        });
        enforceSrv.stdout.on('data', d => process.stdout.write('[enf] ' + d));
        enforceSrv.stderr.on('data', d => process.stderr.write('[enf!] ' + d));
        try {
            await sleep(500);
            const sid = 'sid-' + Date.now() + '-enforce';
            const url = 'ws://127.0.0.1:' + enforcePort + '/relay';
            const dial = () => new Promise((res, rej) => {
                const w = new WebSocket(url);
                const c = [];
                w.on('message', r => c.push(r.toString()));
                w.on('open', () => res({ ws: w, collected: c }));
                w.on('error', rej);
            });
            const phone1 = await dial();
            await phoneHello(phone1.ws, phone1.collected, sid, 'alice@example.com', ident);
            await waitFor(phone1.collected, m => parse(m)?.action === 'waiting');
            phone1.ws.close();
            const ident2 = makeIdentity();
            const phone2 = await dial();
            await phoneHello(phone2.ws, phone2.collected, sid, 'alice@example.com', ident2);
            const err = await waitFor(phone2.collected, m => parse(m)?.action === 'error');
            if (parse(err).reason !== 'hello_rejected') throw new Error('got ' + err);
            phone2.ws.close();
        } finally {
            enforceSrv.kill('SIGTERM');
            try { fs.unlinkSync(enforcePinned); } catch {}
        }
    });

    await test('rejected: oversized hello frame', async () => {
        const phone = await open();
        await waitFor(phone.collected, m => parse(m)?.action === 'challenge');
        // Way over MAX_HELLO_BYTES (4096 by default).
        const huge = JSON.stringify({
            role: 'phone', sid: 'sid-huge-' + Date.now(),
            jid: 'a@example.com', identityKey: ident.pubB64, sig: 'x',
            pad: 'A'.repeat(8192),
        });
        phone.ws.send(huge);
        const err = await waitFor(phone.collected, m => parse(m)?.action === 'error');
        if (parse(err).reason !== 'hello_too_large') throw new Error('got ' + err);
    });

    await test('rejected: JID too long', async () => {
        const phone = await open();
        await waitFor(phone.collected, m => parse(m)?.action === 'challenge');
        phone.ws.send(JSON.stringify({
            role: 'phone', sid: 'sid-jidlen-' + Date.now(),
            jid: 'a'.repeat(300) + '@example.com',
            identityKey: ident.pubB64, sig: 'x',
        }));
        const err = await waitFor(phone.collected, m => parse(m)?.action === 'error');
        if (parse(err).reason !== 'hello_rejected') throw new Error('got ' + err);
    });

    await test('rejected: invalid hello json', async () => {
        const ws = await open();
        ws.ws.send('not-json');
        const err = await waitFor(ws.collected, m => parse(m)?.action === 'error');
        if (parse(err).reason !== 'invalid_hello_json') {
            throw new Error('got ' + err);
        }
    });

    await test('rejected: missing role', async () => {
        const ws = await open();
        ws.ws.send(JSON.stringify({ sid: 'sid-ok-1234' }));
        const err = await waitFor(ws.collected, m => parse(m)?.action === 'error');
        if (parse(err).reason !== 'invalid_hello_fields') throw new Error(err);
    });

    await test('rejected: bad sid characters', async () => {
        const ws = await open();
        ws.ws.send(JSON.stringify({ role: 'browser', sid: 'has spaces!' }));
        const err = await waitFor(ws.collected, m => parse(m)?.action === 'error');
        if (parse(err).reason !== 'invalid_sid') throw new Error(err);
    });

    await test('rejected: duplicate browser on same sid', async () => {
        const sid = 'sid-' + Date.now() + '-dup';
        const b1 = await open();
        b1.ws.send(JSON.stringify({ role: 'browser', sid }));
        await waitFor(b1.collected, m => parse(m)?.action === 'waiting');
        const b2 = await open();
        b2.ws.send(JSON.stringify({ role: 'browser', sid }));
        const err = await waitFor(b2.collected, m => parse(m)?.action === 'error');
        if (parse(err).reason !== 'browser_already_present') throw new Error(err);
        b1.ws.close();
    });

    await test('ping/pong: pre-bridge browser ping gets local pong', async () => {
        const sid = 'sid-' + Date.now() + '-ping1';
        const browser = await open();
        browser.ws.send(JSON.stringify({ role: 'browser', sid }));
        await waitFor(browser.collected, m => parse(m)?.action === 'waiting');
        browser.ws.send('{"type":"ping"}');
        await waitFor(browser.collected, m => parse(m)?.type === 'pong');
        browser.ws.close();
    });

    await test('ping/pong: post-bridge ping is forwarded so phone can answer', async () => {
        // After bridging we want app-level pings to flow end-to-end — the
        // phone's own handler replies with pong, which keeps the OkHttp
        // read-timeout on the phone side warm during idle/slow periods
        // (e.g. while it's processing a long file upload).
        const sid = 'sid-' + Date.now() + '-ping2';
        const browser = await open();
        const phone = await open();
        browser.ws.send(JSON.stringify({ role: 'browser', sid }));
        await phoneHello(phone.ws, phone.collected, sid, 'alice@example.com', ident);
        await waitFor(phone.collected, m => parse(m)?.action === 'bridged');

        // Fake phone auto-responds to app-level pings (matches the real
        // CompanionHttpServer.handleMessage path).
        phone.ws.on('message', (raw) => {
            if (raw.toString() === '{"type":"ping"}') {
                phone.ws.send('{"type":"pong"}');
            }
        });

        browser.ws.send('{"type":"ping"}');
        await waitFor(phone.collected,   m => m === '{"type":"ping"}');
        await waitFor(browser.collected, m => parse(m)?.type === 'pong');

        browser.ws.close(); phone.ws.close();
    });

    await test('full pair flow: paired msg + encrypted-style traffic through bridge', async () => {
        const sid = 'sid-' + Date.now() + '-pair';
        const browser = await open();
        const phone = await open();

        // Browser arrives first (matches the real web flow: page loads, opens WS,
        // then phone scans QR later).
        browser.ws.send(JSON.stringify({ role: 'browser', sid }));
        await waitFor(browser.collected, m => parse(m)?.action === 'waiting');

        await phoneHello(phone.ws, phone.collected, sid, 'alice@example.com', ident);
        await waitFor(browser.collected, m => parse(m)?.action === 'bridged');
        await waitFor(phone.collected, m => parse(m)?.action === 'bridged');

        // Phone sends the "paired" envelope — this is the first thing the real
        // CompanionRelayClient does post-bridge when pairViaRelay primed it.
        phone.ws.send(JSON.stringify({
            action: 'paired',
            sessionId: sid,
            phoneKey: 'fake-base64-pubkey',
        }));
        const pairedRaw = await waitFor(browser.collected, m => parse(m)?.action === 'paired');
        const paired = parse(pairedRaw);
        if (paired.sessionId !== sid) throw new Error('sessionId mismatch in paired msg');
        if (paired.phoneKey !== 'fake-base64-pubkey') throw new Error('phoneKey not passed through');

        // Browser → phone: an encrypted envelope (just a JSON shape; relay doesn't peek).
        const encEnv = { encrypted: { nonce: 'nonce-b64', box: 'box-b64' } };
        browser.ws.send(JSON.stringify(encEnv));
        const got = await waitFor(phone.collected, m => parse(m)?.encrypted);
        if (parse(got).encrypted.nonce !== 'nonce-b64') throw new Error('encrypted envelope mangled');

        // Phone → browser: reconnect-style ack (proves bidirectional).
        phone.ws.send(JSON.stringify({ action: 'reconnected', buildTs: 123, currentSeq: 7 }));
        await waitFor(browser.collected, m => parse(m)?.action === 'reconnected');

        browser.ws.close(); phone.ws.close();
    });

    await test('open relay: empty whitelist file accepts any JID', async () => {
        // Spin up a second relay process with an empty allowlist on a fresh
        // port and confirm a random JID gets bridged without rejection.
        const openPort = PORT + 1;
        const openFile = path.join(os.tmpdir(), `relay-allowed-empty-${process.pid}.txt`);
        fs.writeFileSync(openFile, '# nothing here on purpose\n');
        const openSrv = spawn(process.execPath, [path.join(__dirname, '..', 'server.js')], {
            env: { ...process.env, PORT: String(openPort), ALLOWED_FILE: openFile },
            stdio: ['ignore', 'pipe', 'pipe'],
        });
        openSrv.stdout.on('data', d => process.stdout.write('[open] ' + d));
        openSrv.stderr.on('data', d => process.stderr.write('[open!] ' + d));
        try {
            await sleep(500);
            const sid = 'sid-' + Date.now() + '-open';
            const browser = await new Promise((res, rej) => {
                const w = new WebSocket('ws://127.0.0.1:' + openPort + '/relay');
                const c = [];
                w.on('message', r => c.push(r.toString()));
                w.on('open', () => res({ ws: w, collected: c }));
                w.on('error', rej);
            });
            const phone = await new Promise((res, rej) => {
                const w = new WebSocket('ws://127.0.0.1:' + openPort + '/relay');
                const c = [];
                w.on('message', r => c.push(r.toString()));
                w.on('open', () => res({ ws: w, collected: c }));
                w.on('error', rej);
            });
            browser.ws.send(JSON.stringify({ role: 'browser', sid }));
            // The open relay still enforces identity; sign the challenge.
            const openIdent = makeIdentity();
            const challenge = await waitFor(phone.collected, m => parse(m)?.action === 'challenge');
            const nonce = Buffer.from(parse(challenge).nonce, 'base64');
            const sig = crypto.sign(null, nonce, openIdent.privateKey);
            phone.ws.send(JSON.stringify({
                role: 'phone', sid, jid: 'rando@anywhere.test',
                identityKey: openIdent.pubB64,
                sig: sig.toString('base64'),
            }));
            await waitFor(phone.collected, m => parse(m)?.action === 'bridged');
            browser.ws.close(); phone.ws.close();
        } finally {
            openSrv.kill('SIGTERM');
            try { fs.unlinkSync(openFile); } catch {}
        }
    });

    await test('url sid: hello sid must match the URL ?sid= (LB routing sanity)', async () => {
        const ws = await open('?sid=routed-here');
        ws.ws.send(JSON.stringify({ role: 'browser', sid: 'different-sid-1234' }));
        const err = await waitFor(ws.collected, m => parse(m)?.action === 'error');
        if (parse(err).reason !== 'sid_routing_mismatch') throw new Error('got ' + err);
    });

    await test('url sid: matching URL+hello passes', async () => {
        const sid = 'sid-' + Date.now() + '-urlmatch';
        const browser = await open('?sid=' + sid);
        browser.ws.send(JSON.stringify({ role: 'browser', sid }));
        await waitFor(browser.collected, m => parse(m)?.action === 'waiting');
        browser.ws.close();
    });

    await test('grace window: phone reconnects fast -> browser stays bridged', async () => {
        const sid = 'sid-' + Date.now() + '-grace';
        const browser = await open();
        const phone1 = await open();
        browser.ws.send(JSON.stringify({ role: 'browser', sid }));
        await phoneHello(phone1.ws, phone1.collected, sid, 'alice@example.com', ident);
        await waitFor(browser.collected, m => parse(m)?.action === 'bridged');

        let browserClosed = false;
        browser.ws.once('close', () => { browserClosed = true; });

        // Phone disconnects then rejoins within the grace window (400ms).
        phone1.ws.close();
        await sleep(100);
        const phone2 = await open();
        await phoneHello(phone2.ws, phone2.collected, sid, 'alice@example.com', ident);
        await waitFor(phone2.collected, m => parse(m)?.action === 'bridged');

        // Browser must NOT have been notified — that's the point of the grace.
        if (browserClosed) throw new Error('browser was torn down during grace window');

        // Traffic flows again, end-to-end.
        phone2.ws.send('ping-after-grace');
        await waitFor(browser.collected, m => m === 'ping-after-grace');

        browser.ws.close(); phone2.ws.close();
    });

    await test('grace expires: phone gone past window -> browser does close', async () => {
        const sid = 'sid-' + Date.now() + '-expire';
        const browser = await open();
        const phone = await open();
        browser.ws.send(JSON.stringify({ role: 'browser', sid }));
        await phoneHello(phone.ws, phone.collected, sid, 'alice@example.com', ident);
        await waitFor(browser.collected, m => parse(m)?.action === 'bridged');

        const closed = new Promise(r => browser.ws.once('close', r));
        phone.ws.close();
        // GRACE is 400ms in tests; give buffer.
        await Promise.race([
            closed,
            sleep(2000).then(() => { throw new Error('browser was not closed after grace'); }),
        ]);
    });

    console.log(`\n${passed} passed, ${failed} failed`);
    cleanup();
    process.exit(failed === 0 ? 0 : 1);
}

main().catch(e => { console.error(e); cleanup(); process.exit(1); });
