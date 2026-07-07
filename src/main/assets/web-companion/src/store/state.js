/**
 * Simple state container (plain fields + a set() accessor). Components read
 * fields directly and re-render on their own signals; there is no subscription
 * here (an unused on()/_notify() emitter was removed).
 */

export class AppState {
    constructor() {
        this.paired = false;
        this.phoneOnline = false;
        this.sessionId = null;
        this.sessionKey = null;
        this.phoneJid = null;
        this.conversations = [];
        this.currentConversation = null;
        this.messages = [];
    }

    set(key, value) {
        this[key] = value;
    }
}
