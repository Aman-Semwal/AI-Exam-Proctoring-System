package com.proctor.proctorbackend.common.exception;

import com.proctor.proctorbackend.question.bulk.dto.BulkSaveItemError;

import java.util.List;

/** A bulk save was refused because some items are invalid; nothing was saved. */
public class BulkValidationException extends RuntimeException {

    private final List<BulkSaveItemError> errors;

    public BulkValidationException(List<BulkSaveItemError> errors) {
        super("Some questions are invalid");
        this.errors = List.copyOf(errors);
    }

    public List<BulkSaveItemError> getErrors() {
        return errors;
    }
}
