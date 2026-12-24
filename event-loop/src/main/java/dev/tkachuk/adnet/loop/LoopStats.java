package dev.tkachuk.adnet.loop;

/**
 * How a loop is doing, readable from any thread.
 *
 * @param rounds how often the loop woke up
 * @param busyNanos time spent working, not waiting for sockets
 * @param longestRoundNanos the longest the loop has kept every other connection waiting since the last call
 * @param waitingTasks tasks other threads have handed over that have not run yet
 * @param failedTasks tasks and timers that threw an exception
 */
public record LoopStats(long rounds, long busyNanos, long longestRoundNanos, int waitingTasks, long failedTasks) {}
