package com.proctor.proctorbackend.question.bulk.dto;

/** Why the question at {@code index} of a bulk save was rejected. */
public record BulkSaveItemError(int index, String message) {}
