package android.os;

import java.util.PriorityQueue;

/** Deterministic callbacks and virtual time for the transport's posted begin and watch jobs. */
public class Handler {
    private record Task(long at, long order, Runnable job) implements Comparable<Task> {
        public int compareTo(Task other) {
            int byTime = Long.compare(at, other.at);
            return byTime == 0 ? Long.compare(order, other.order) : byTime;
        }
    }
    static long now;
    static long order;
    static final PriorityQueue<Task> queue = new PriorityQueue<>();

    public Handler(Looper ignored) {}
    public boolean post(Runnable job) { return postDelayed(job, 0); }
    public boolean postDelayed(Runnable job, long delay) { queue.add(new Task(now + delay, ++order, job)); return true; }
    public void removeCallbacks(Runnable job) { queue.removeIf(task -> task.job() == job); }

    public static void advance(long millis) {
        long end = now + millis;
        while (!queue.isEmpty() && queue.peek().at() <= end) {
            Task next = queue.remove();
            now = next.at();
            next.job().run();
        }
        now = end;
    }
    public static void reset() { queue.clear(); now = 0; order = 0; }
}
