package dev.tkachuk.adnet.service;

import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.time.Duration;
import org.jspecify.annotations.Nullable;

/** A thread for work that may wait. If it ends by an error, the health check says so instead of nobody noticing. */
public final class Worker {

    private static final Logger LOG = System.getLogger(Worker.class.getName());

    private final Thread thread;
    private volatile boolean stopping;
    private volatile @Nullable Throwable death;

    /** What a worker does until it is told to stop. */
    public interface Job {
        /**
         * Called again and again.
         *
         * @throws InterruptedException when it was waiting while the worker was told to stop
         */
        void round() throws InterruptedException;
    }

    private Worker(String name, Job job) {
        this.thread = Thread.ofPlatform().name(name).unstarted(() -> run(job));
    }

    public static Worker start(String name, Job job) {
        Worker worker = new Worker(name, job);
        worker.thread.start();
        return worker;
    }

    private void run(Job job) {
        try {
            while (!stopping) {
                job.round();
            }
        } catch (InterruptedException e) {
            if (!stopping) {
                death = e;
                LOG.log(Level.ERROR, "worker " + thread.getName() + " was interrupted by a stranger", e);
            }
        } catch (RuntimeException | Error e) {
            death = e;
            LOG.log(Level.ERROR, "worker " + thread.getName() + " died", e);
        }
    }

    public String name() {
        return thread.getName();
    }

    /** What ended this worker, if it did not end because it was told to. */
    public @Nullable Throwable death() {
        return death;
    }

    /** Tells the worker to stop, wakes it if it waits, and waits for it to end. */
    public void stop(Duration patience) {
        stopping = true;
        thread.interrupt();
        try {
            if (!thread.join(patience)) {
                LOG.log(Level.WARNING, "worker " + thread.getName() + " is still busy " + patience + " after its end");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
