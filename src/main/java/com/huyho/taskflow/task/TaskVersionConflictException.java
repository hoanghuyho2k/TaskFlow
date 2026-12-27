package com.huyho.taskflow.task;

public class TaskVersionConflictException extends RuntimeException {

    private final long currentVersion;

    public TaskVersionConflictException(Long taskId, long expectedVersion, long currentVersion) {
        super("Task " + taskId + " has changed since version " + expectedVersion
                + " (current version " + currentVersion + "). Reload it and try again.");
        this.currentVersion = currentVersion;
    }

    public long getCurrentVersion() {
        return currentVersion;
    }
}
