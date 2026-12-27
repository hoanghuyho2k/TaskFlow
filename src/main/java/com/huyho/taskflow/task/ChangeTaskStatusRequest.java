package com.huyho.taskflow.task;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;

public record ChangeTaskStatusRequest(
        @NotNull(message = "Status is required") TaskStatus status,
        @PositiveOrZero(message = "Version must not be negative") Long version) {
}
