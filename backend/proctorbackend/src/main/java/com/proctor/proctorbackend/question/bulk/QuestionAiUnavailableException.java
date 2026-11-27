package com.proctor.proctorbackend.question.bulk;

/** The AI that reads non-template question files failed or returned something unusable. */
public class QuestionAiUnavailableException extends RuntimeException {
    public QuestionAiUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
