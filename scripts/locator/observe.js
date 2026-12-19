// Frida Java bridge is supplied by the host. All observers are scoped to a single
// experiment window and always let the original method return or throw unchanged.
'use strict';

let active = null;
let installed = false;
const LIMIT = 32;
let keyword;

function trace() {
    return {
        faults: 0, executions: 0, keywordExecutions: 0, linkedCallbacks: 0,
        linkedRecentCallbacks: 0, keyboardSubmits: 0, recentDispatches: 0,
        keywordEdits: 0, suggestionRenders: 0, suggestionClicks: 0, clickCandidates: {},
        callbackNoCode: 0, callbackOK: 0, callbackError: 0, consumedResponses: 0,
        nullResponses: 0, emptyRowResponses: 0, nonemptyRowResponses: 0,
    };
}

function guard(state, action) {
    if (!state) return;
    try { action(); } catch (_) { state.trace.faults++; }
}

function same(a, b) {
    return a != null && b != null && a.$isSameObject(b);
}

function retain(state, object) {
    if (object == null || state.held.length >= 256) throw new Error('Object limit');
    const copy = Java.retain(object);
    state.held.push(copy);
    return copy;
}

function fixed(value) {
    return value != null && value.toString().trim() === keyword;
}

function wire(symbols, attachMode) {
    if (Java.use('android.app.Application').getProcessName().toString() !==
        'com.google.android.apps.maps') throw new Error('Maps main process required');
    // Attach-mode original-call recursion was observed on the reference Pixel.
    if (attachMode) Java.deoptimizeEverything();
    function method(role) {
        const spec = symbols[role];
        const target = Java.use(spec.owner)[spec.name].overload(...spec.params);
        if (target.returnType.className !== spec.returns)
            throw new Error('Return type mismatch on ' + role);
        return target;
    }
    function field(role) {
        const spec = symbols[role];
        const f = Java.use(spec.owner).class.getDeclaredField(spec.name);
        if (!Java.use(spec.type).class.isAssignableFrom(f.getType()))
            throw new Error('Field type mismatch on ' + role);
        f.setAccessible(true);
        return f;
    }
    const dispatcher = field('dispatcher');
    const activeRequest = field('activeRequest');
    const requestOrigin = field('requestOrigin');
    const requestText = field('requestText');
    const responseRows = field('responseRows');
    const List = Java.use('java.util.List');

    function watch(role, enter, leave) {
        const target = method(role);
        target.implementation = function (...args) {
            const state = active;
            let token;
            guard(state, () => { token = enter && enter(state, this, args); });
            let value;
            let completed = false;
            try {
                value = target.call(this, ...args);
                completed = true;
                return value;
            } finally {
                // An asynchronous end/reset may have released this window's references.
                if (leave && state === active) {
                    guard(state, () => leave(state, this, args, token, value, completed));
                }
            }
        };
    }

    watch('edit', (s, owner, args) => { if (fixed(args[0])) s.trace.keywordEdits++; });
    watch('render', s => { s.trace.suggestionRenders++; });
    const click = symbols.suggestionClick;
    let clickNames = click.alternatives || [click.name];
    if (click.enumeratePresenter) {
        clickNames = [];
        // The module scanner independently identified both the Maps presenter and
        // its event type. Limit trials to declared, concrete methods of that shape.
        for (const m of Java.use(click.owner).class.getDeclaredMethods()) {
            const args = m.getParameterTypes();
            if (args.length === 1 && args[0].getName().toString() === click.params[0] &&
                m.getReturnType().getName().toString() === 'void' &&
                (m.getModifiers() & (8 | 1024)) === 0) clickNames.push(m.getName().toString());
        }
        if (clickNames.length < 1 || clickNames.length > 8)
            throw new Error('Could not narrow the Maps presenter click');
    }
    for (const name of clickNames) {
        const role = 'suggestionClick_' + name;
        symbols[role] = {...click, name};
        watch(role, s => {
            s.trace.suggestionClicks++;
            s.trace.clickCandidates[name] = (s.trace.clickCandidates[name] || 0) + 1;
        });
    }
    watch('submit', (s, owner, args) => {
        if (Java.cast(args[0], Java.use('java.lang.Enum')).name().toString() === 'ENTER_KEY')
            s.trace.keyboardSubmits++;
    });
    watch('recentClick', (s, row) => {
        const id = Process.getCurrentThreadId();
        const previous = s.dispatchers[id];
        s.dispatchers[id] = retain(s, dispatcher.get(row));
        return { id, previous };
    }, (s, row, args, token) => {
        if (token) s.dispatchers[token.id] = token.previous;
    });
    watch('dispatch', (s, owner, args) => {
        if (same(owner, s.dispatchers[Process.getCurrentThreadId()]) &&
            args[2] == null && args[3] != null && (args.length === 4 || args[4] == null) &&
            fixed(args[1] == null || args[1].toString().trim() === '' ? args[0] : args[1])) {
            s.origin = retain(s, args[3]);
            s.trace.recentDispatches++;
        }
    });
    watch('execute', (s, manager, args) => {
        s.trace.executions++;
        if (s.flights.length >= LIMIT) throw new Error('Request limit');
        s.flights.push({
            manager: retain(s, manager), request: retain(s, args[0]),
            keyword: false, origin: false, response: null,
        });
    });
    // Maps reads its own request proto while executing. Inspect only the returned
    // value belonging to an observed request. Never call a candidate getter to probe it.
    watch('proto', null, (s, request, args, token, proto, completed) => {
        if (!completed || proto == null) return;
        const f = s.flights.find(flight => same(flight.request, request));
        if (!f) return;
        if (!f.keyword && fixed(requestText.get(proto))) {
            f.keyword = true;
            s.trace.keywordExecutions++;
        }
        if (s.origin && same(s.origin, requestOrigin.get(proto))) f.origin = true;
    });
    watch('callback', (s, manager, args) => {
        const request = activeRequest.get(manager);
        const f = s.flights.find(flight => flight.keyword &&
            same(flight.manager, manager) && same(flight.request, request));
        if (!f) return null;
        if (args[1] == null) {
            s.trace.callbackNoCode++;
        } else if (Java.cast(args[1], Java.use('java.lang.Enum')).name().toString() === 'OK') {
            s.trace.callbackOK++;
        } else {
            s.trace.callbackError++;
            return null;
        }
        if (args[0] == null) {
            s.trace.nullResponses++;
            return null;
        }
        const empty = Java.cast(responseRows.get(args[0]), List).size() === 0;
        s.trace[empty ? 'emptyRowResponses' : 'nonemptyRowResponses']++;
        f.response = retain(s, args[0]);
        f.consumed = false;
        return f;
    }, (s, manager, args, token, value, completed) => {
        if (token && completed && token.consumed) {
            s.trace.linkedCallbacks++;
            if (token.origin) s.trace.linkedRecentCallbacks++;
        }
    });
    watch('consume', null, (s, request, args, token, value, completed) => {
        if (!completed) return;
        const f = s.flights.find(flight => same(flight.request, request) && same(flight.response, args[0]));
        if (f) {
            f.consumed = true;
            s.trace.consumedResponses++;
        }
    });
    return clickNames;
}

rpc.exports = {
    install(symbols, attachMode, query) {
        if (query !== '广州塔' && query !== '星巴克') throw new Error('Unknown public query');
        keyword = query;
        return new Promise((resolve, reject) => Java.perform(() => {
            try {
                const names = wire(symbols, attachMode);
                installed = true;
                resolve(names);
            } catch (e) { reject(e); }
        }));
    },
    begin() {
        if (!installed || active) throw new Error('Observer unavailable');
        const state = {trace: trace(), flights: [], held: [], dispatchers: {}, origin: null};
        active = state;
        state.timeout = setTimeout(() => {
            if (active !== state) return;
            active = null;
            Java.performNow(() => { for (const object of state.held) object.$dispose(); });
        }, 90000);
    },
    end() {
        if (!active) throw new Error('No active observation');
        const state = active;
        active = null;
        clearTimeout(state.timeout);
        Java.performNow(() => { for (const object of state.held) object.$dispose(); });
        return state.trace;
    },
};
