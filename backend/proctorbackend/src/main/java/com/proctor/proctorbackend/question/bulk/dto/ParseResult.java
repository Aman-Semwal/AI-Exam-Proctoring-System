package com.proctor.proctorbackend.question.bulk.dto;

import java.util.List;

/** Result of reading an uploaded question file; nothing in it has been saved. */
public record ParseResult(ParseSource source, List<DraftQuestion> questions, List<String> warnings) {}
