package dev.tkachuk.adnet.loop;

/** Something a loop will do later. Belongs to the loop's thread, like everything the loop hands out. */
public final class Timer {

    /** The neighbours in the list of the timer's slot. A timer that is in no list is its own neighbour. */
    Timer previous = this;

    Timer next = this;

    final long deadlineTick;
    final Runnable action;

    Timer(long deadlineTick, Runnable action) {
        this.deadlineTick = deadlineTick;
        this.action = action;
    }

    /** Returns false when the timer has already gone off or was cancelled before. */
    public boolean cancel() {
        return unlink();
    }

    boolean unlink() {
        if (next == this) {
            return false;
        }
        previous.next = next;
        next.previous = previous;
        previous = this;
        next = this;
        return true;
    }

    /** Puts {@code timer} at the end of the list that this one is the head of. */
    void append(Timer timer) {
        timer.previous = previous;
        timer.next = this;
        previous.next = timer;
        previous = timer;
    }

    boolean isAlone() {
        return next == this;
    }
}
