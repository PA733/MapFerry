import android.os.Handler;
import com.ypemc.mapferry.hook.TransportHarness;
import com.ypemc.mapferry.ipc.SearchClient;
import io.grpc.Status.Code;

public class TransportStateFixture {
    private static final long HIGH = 0xfff123456789abcdL;
    private static final String PUBLIC = "0x3402ff718c5ff213:0x881f42b46d6c3c0f";
    private static String id(long low) { return "0x" + Long.toHexString(HIGH) + ":0x" + Long.toHexString(low); }
    private static void check(boolean value, String why) { if (!value) throw new AssertionError(why); }
    private static atlo create(String id, asyb manager, String key) {
        atlo handle = new atlo(id);
        if (manager != null) {
            handle.j.b = new asya(manager, key);
            manager.g.put(key, handle);
        } else {
            handle.j.b = new Object();
            handle.j.c.e = handle;
        }
        return handle;
    }
    private static SearchClient.Call begin(atlo h, int index, boolean network, long expectedLow) {
        h.c();
        check(h.starts == 0, "candidate began original transport before resolution");
        Handler.advance(0);
        check(SearchClient.calls.size() == index + 1, "service starts");
        SearchClient.Call call = SearchClient.calls.get(index);
        check((call.detail() != null) == network && call.low() == expectedLow && call.high() == HIGH,
                "wrong identity/service operation");
        return call;
    }
    private static void failed(atlo h) {
        check(h.i && h.stops == 1 && h.errors == 1 && h.successes == 0 && h.starts == 0
                && h.f == Code.UNAVAILABLE, "expected single closed error");
    }
    private static void success(atlo h, long low) {
        check(h.i && h.stops == 1 && h.successes == 1 && h.errors == 0 && h.starts == 0
                && ("fixture-" + low).equals(h.delivered), "expected original completion callback for this place");
    }
    private static void passed(String name) { System.out.println("CASE\t" + name); }

    // Reuse the same bridge, manager key, and full place ID. Only Maps' request handle changes on retry.
    private static void reopenAfterFailure(boolean offlinePolicy) throws Exception {
        TransportHarness.reset();
        asyb manager = new asyb();
        atlo first = create(id(-1), manager, "tower");
        first.l.online = !offlinePolicy;
        SearchClient.Call original = begin(first, 0, !offlinePolicy, -1);
        if (offlinePolicy) original.found(); // Local registry recognizes an owned place while offline.
        else original.unavailable(); // An allowed provider request reported a transport failure.
        failed(first);

        atlo retry = create(id(-1), manager, "tower");
        SearchClient.Call restored = begin(retry, 1, true, -1);
        original.found();
        original.missing();
        check(!retry.i && retry.starts == 0 && manager.g.get("tower") == retry,
                "old reply changed the reopened card");
        restored.found();
        Handler.advance(25_000);
        success(retry, -1);
        failed(first);
        check(SearchClient.calls.size() == 2, "unexpected extra lookup after retry");
        passed(offlinePolicy ? "owned place reopened online after an offline ownership check"
                : "same place retries successfully after a provider connection error");
    }

    private static void reconnectDuringLookup() throws Exception {
        TransportHarness.reset();
        asyb manager = new asyb();
        atlo first = create(id(-1), manager, "tower");
        SearchClient.Call interrupted = begin(first, 0, true, -1);
        first.l.online = false;
        Handler.advance(200);
        check(interrupted.cancelled()[0] && SearchClient.calls.size() == 2, "lost connection during detail fetch");
        SearchClient.Call ownership = SearchClient.calls.get(1);
        check(ownership.owner() != null && ownership.high() == HIGH && ownership.low() == -1,
                "offline lookup must resolve the same full alias locally");

        atlo retry = create(id(-1), manager, "tower");
        SearchClient.Call restored = begin(retry, 2, true, -1);
        // The network returns and the old transport replies before the next publication watchdog tick.
        interrupted.found();
        ownership.found();
        check(first.i && first.stops == 1 && first.successes + first.errors + first.starts == 0,
                "replaced offline request delivered a stale outcome");
        check(manager.g.get("tower") == retry && !retry.i, "old lookup detached the new subscriber");
        restored.found();
        ownership.missing();
        interrupted.unavailable();
        Handler.advance(25_000);
        success(retry, -1);
        check(SearchClient.calls.size() == 3, "reconnect started duplicate lookups");
        passed("reconnect and reopen during an offline ownership check suppresses both old replies");
    }

    public static void main(String[] args) throws Exception {
        // cfts.r (9) carries action 4 and the tapped home element 6986.
        for (byte[] wire : new byte[][]{
                {74, 7, 34, 3, 16, (byte) 202, 54, 96, 4},
                {74, 7, 34, 3, 16, (byte) 202, 54, 96, 5},
                {74, 7, 34, 3, 16, (byte) 203, 54, 96, 4},
                {74, 9, 34, 3, 16, (byte) 202, 54, 96, 4, 56, 89},
                {74, 9, 34}, {}}) {
            TransportHarness.reset();
            atlo selection = create(id(-5), new asyb(), "home");
            selection.m.wire = wire;
            var query = begin(selection, 0, true, -5);
            check(SearchClient.fromSuggestion == (wire.length == 9 && wire[5] == (byte) 202 && wire[8] == 4),
                    "only an exact native tap can redeem a home result");
            query.found();
            success(selection, -5);
        }
        passed("home selection distinguished from prefetch, unrelated action, history and malformed requests");
        TransportHarness.reset();
        atlo h = create(PUBLIC, null, null);
        h.c();
        check(h.starts == 1 && SearchClient.calls.isEmpty(), "public Google request must pass synchronously");
        passed("public Google request starts without consulting the module");

        TransportHarness.reset();
        h = create(id(-1), null, null);
        SearchClient.Call call = begin(h, 0, true, -1);
        h.c();
        Handler.advance(0);
        check(SearchClient.calls.size() == 1, "duplicate pending start");
        call.missing(); call.missing(); call.unavailable();
        check(h.starts == 1 && !h.i && h.errors == 0 && SearchClient.calls.size() == 1, "repeat native start on miss");
        passed("asynchronous miss re-enters the native start exactly once");

        TransportHarness.reset();
        h = create(id(-1), new asyb(), "tower");
        call = begin(h, 0, true, -1);
        call.found(); call.found(); call.unavailable();
        success(h, -1);
        passed("owned response reaches the native result callback exactly once");

        TransportHarness.reset();
        h = create(id(-1), null, null);
        call = begin(h, 0, true, -1); call.unavailable(); call.found();
        failed(h);
        passed("provider failure terminates through the native error callback");

        TransportHarness.reset();
        h = create(id(-1), null, null);
        call = begin(h, 0, true, -1); call.wrongPair();
        failed(h);
        passed("wrong high half in a service reply terminates without replay");

        TransportHarness.reset();
        asyb indexed = new asyb();
        h = create(id(-1), indexed, "tower");
        call = begin(h, 0, true, -1);
        TransportHarness.clear(); TransportHarness.clear(); call.found();
        check(call.cancelled()[0] && h.stops == 1 && h.starts + h.errors + h.successes == 0
                && indexed.g.isEmpty(), "clear/late reply");
        passed("foreground teardown cancels IPC and detaches only the active subscriber");

        TransportHarness.reset();
        indexed = new asyb();
        atlo old = create(id(-1), indexed, "shared");
        SearchClient.Call stale = begin(old, 0, true, -1);
        atlo replacement = create(id(-2), indexed, "shared");
        SearchClient.Call fresh = begin(replacement, 1, true, -2);
        Handler.advance(200);
        check(stale.cancelled()[0] && old.i && indexed.g.get("shared") == replacement, "removed replacement");
        stale.found(); fresh.found(); success(replacement, -2);
        check(old.successes + old.starts + old.errors == 0, "old callback leaked");
        passed("replacement at the same manager key suppresses the stale result");

        TransportHarness.reset();
        indexed = new asyb();
        old = create(id(-1), indexed, "one");
        stale = begin(old, 0, true, -1);
        replacement = create(id(-2), indexed, "two");
        fresh = begin(replacement, 1, true, -2);
        fresh.found(); stale.found();
        success(old, -1); success(replacement, -2);
        passed("independent published handles can complete in reverse order");

        TransportHarness.reset();
        h = create(id(-1), null, null);
        h.l.online = false;
        call = begin(h, 0, false, -1); call.found();
        failed(h);
        passed("offline owned place checks local ownership without starting a provider request");

        TransportHarness.reset();
        TransportHarness.allowed = false;
        h = create(id(-2), null, null);
        h.l.online = false;
        call = begin(h, 0, false, -2);
        call.marker(-2); call.marker(-2);
        success(h, -2);
        check(SearchClient.calls.size() == 1, "a marker must not require an online lookup");
        passed("map label opens a local card once without location or online access");

        TransportHarness.reset();
        TransportHarness.allowed = false;
        h = create(id(-2), null, null);
        call = begin(h, 0, false, -2);
        call.marker(-3);
        failed(h);
        passed("a stale marker snapshot cannot open a different card");

        TransportHarness.reset();
        h = create(id(-1), null, null);
        TransportHarness.allowed = false;
        call = begin(h, 0, false, -1); call.missing();
        check(h.starts == 1 && !h.i && SearchClient.calls.size() == 1, "foreign offline miss");
        passed("offline unowned candidate resumes the native offline flow");

        TransportHarness.reset();
        h = create(id(-1), null, null);
        call = begin(h, 0, true, -1);
        TransportHarness.allowed = false;
        Handler.advance(200); call.found();
        check(call.cancelled()[0] && SearchClient.calls.size() == 2 && SearchClient.calls.get(1).owner() != null,
                "policy change must cancel provider work then check ownership locally");
        SearchClient.calls.get(1).found();
        failed(h);
        passed("loss of regional eligibility cancels an active provider request");

        TransportHarness.reset();
        h = create(id(-1), null, null);
        call = begin(h, 0, true, -1);
        h.l.online = false;
        Handler.advance(200);
        SearchClient.calls.get(1).missing(); call.found();
        check(call.cancelled()[0] && h.starts == 1 && !h.i && h.successes == 0,
                "a genuine offline miss should retain its native route");
        passed("unowned place resumes native once when network policy changes mid-request");

        TransportHarness.reset();
        h = create(id(-1), null, null);
        call = begin(h, 0, true, -1);
        h.a();
        Handler.advance(200); call.found();
        check(call.cancelled()[0] && h.stops == 1 && h.starts + h.successes + h.errors == 0,
                "late IPC after native handle termination");
        passed("host termination cancels pending IPC and suppresses late delivery");

        TransportHarness.reset();
        h = create(id(-1), null, null);
        call = begin(h, 0, true, -1);
        Handler.advance(25_000); call.found();
        failed(h);
        passed("deadline suppresses a late success");

        TransportHarness.reset();
        h = create(id(-1), null, null);
        h.p = new Object(); h.c(); Handler.advance(0);
        check(h.starts + h.stops + h.errors + h.successes == 0 && SearchClient.calls.isEmpty(), "active backend leg");
        passed("already-started backend leg is left alone");

        TransportHarness.reset();
        h = create(id(-1), null, null);
        h.j.c.e = null;
        h.c(); Handler.advance(0);
        check(SearchClient.calls.isEmpty(), "unpublished decoder requested a place");
        h.j.c.e = h;
        Handler.advance(25);
        check(SearchClient.calls.size() == 1, "delayed decoder publication was lost");
        SearchClient.calls.get(0).found(); success(h, -1);
        passed("decoder publication after native start is observed without a second hook");
        reopenAfterFailure(true);
        reopenAfterFailure(false);
        reconnectDuringLookup();
        System.out.println("OK\tJVM-transport");
    }
}
