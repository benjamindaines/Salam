/**
 * ChatStore unit tests
 *
 * Run with: node --test src/main/assets/web-companion/tests/chatStore.test.js
 */

import { test } from 'node:test';
import assert from 'node:assert/strict';
import { ChatStore } from '../src/store/chatStore.js';

test('addMessage: dedups by uuid', () => {
    const s = new ChatStore();
    assert.equal(s.addMessage('A', { uuid: 'm1', body: 'hi' }), true);
    assert.equal(s.addMessage('A', { uuid: 'm1', body: 'hi again' }), false);
    assert.equal(s.getMessages('A').length, 1);
});

test('addMessage: separates per conversation', () => {
    const s = new ChatStore();
    s.addMessage('A', { uuid: 'm1' });
    s.addMessage('B', { uuid: 'm2' });
    assert.equal(s.getMessages('A').length, 1);
    assert.equal(s.getMessages('B').length, 1);
    assert.equal(s.getMessages('A')[0].uuid, 'm1');
    assert.equal(s.getMessages('B')[0].uuid, 'm2');
});

test('setMessages: clones the array (no aliasing)', () => {
    const s = new ChatStore();
    const external = [{ uuid: 'm1' }, { uuid: 'm2' }];
    s.setMessages('A', external);
    external.push({ uuid: 'm3' });
    assert.equal(s.getMessages('A').length, 2);
});

test('updateMessage: patches matching message in place', () => {
    const s = new ChatStore();
    s.addMessage('A', { uuid: 'm1', status: 1 });
    s.updateMessage('A', 'm1', { status: 3, body: 'edited' });
    assert.equal(s.getMessages('A')[0].status, 3);
    assert.equal(s.getMessages('A')[0].body, 'edited');
});

test('updateMessage: returns null if not found', () => {
    const s = new ChatStore();
    assert.equal(s.updateMessage('A', 'nope', { status: 2 }), null);
});

test('updateMessageByUuid: finds across conversations', () => {
    const s = new ChatStore();
    s.addMessage('A', { uuid: 'm1', status: 1 });
    s.addMessage('B', { uuid: 'm2', status: 1 });
    const r = s.updateMessageByUuid('m2', { status: 4 });
    assert.equal(r.convUuid, 'B');
    assert.equal(s.getMessages('B')[0].status, 4);
});

test('removeMessage: removes and returns true', () => {
    const s = new ChatStore();
    s.addMessage('A', { uuid: 'm1' });
    assert.equal(s.removeMessage('A', 'm1'), true);
    assert.equal(s.getMessages('A').length, 0);
    assert.equal(s.removeMessage('A', 'm1'), false);
});

test('prependMessages: prepends + dedups older messages', () => {
    const s = new ChatStore();
    s.addMessage('A', { uuid: 'm2', timestamp: 200 });
    s.prependMessages('A', [
        { uuid: 'm0', timestamp: 0 },
        { uuid: 'm1', timestamp: 100 },
        { uuid: 'm2', timestamp: 200 } // dup — skipped
    ]);
    const msgs = s.getMessages('A');
    assert.equal(msgs.length, 3);
    assert.equal(msgs[0].uuid, 'm0');
    assert.equal(msgs[2].uuid, 'm2');
});

test('setActiveConv: emits activeChanged with prev/next', () => {
    const s = new ChatStore();
    const events = [];
    s.on('activeChanged', (next, prev) => events.push([prev, next]));
    s.setActiveConv('A');
    s.setActiveConv('B');
    s.setActiveConv('B'); // no-op
    assert.deepEqual(events, [[null, 'A'], ['A', 'B']]);
    assert.equal(s.getActiveConvUuid(), 'B');
    assert.equal(s.isActive('B'), true);
});

test('events: messageAdded emits once per unique uuid', () => {
    const s = new ChatStore();
    const seen = [];
    s.on('messageAdded', (c, m) => seen.push(m.uuid));
    s.addMessage('A', { uuid: 'm1' });
    s.addMessage('A', { uuid: 'm1' }); // dup
    s.addMessage('A', { uuid: 'm2' });
    assert.deepEqual(seen, ['m1', 'm2']);
});

test('events: off removes handler', () => {
    const s = new ChatStore();
    const seen = [];
    const handler = (c, m) => seen.push(m.uuid);
    const unsub = s.on('messageAdded', handler);
    s.addMessage('A', { uuid: 'm1' });
    unsub();
    s.addMessage('A', { uuid: 'm2' });
    assert.deepEqual(seen, ['m1']);
});

test('setMeta: merges patches', () => {
    const s = new ChatStore();
    s.setMeta('A', { fullLoad: true, memberCount: 5 });
    s.setMeta('A', { memberCount: 6 });
    assert.deepEqual(s.getMeta('A'), { fullLoad: true, memberCount: 6 });
});

test('removeConv: clears and emits', () => {
    const s = new ChatStore();
    s.addMessage('A', { uuid: 'm1' });
    s.setActiveConv('A');
    const events = [];
    s.on('convRemoved', (u) => events.push(u));
    s.on('activeChanged', (next, prev) => events.push({ prev, next }));
    s.removeConv('A');
    assert.equal(s.hasConv('A'), false);
    assert.equal(s.getActiveConvUuid(), null);
    assert.equal(events[0], 'A');
    assert.deepEqual(events[1], { prev: 'A', next: null });
});

test('clear: wipes everything', () => {
    const s = new ChatStore();
    s.addMessage('A', { uuid: 'm1' });
    s.setActiveConv('A');
    s.setStories([{ id: 1 }]);
    s.clear();
    assert.equal(s.getMessages('A').length, 0);
    assert.equal(s.getActiveConvUuid(), null);
    assert.equal(s.getStories(), null);
});

test('hasMessage', () => {
    const s = new ChatStore();
    s.addMessage('A', { uuid: 'm1' });
    assert.equal(s.hasMessage('A', 'm1'), true);
    assert.equal(s.hasMessage('A', 'm2'), false);
    assert.equal(s.hasMessage('B', 'm1'), false);
});
