package io.codesmith.doc_to_fhir.exceptions;

public class PoisonPillDocumentException extends RuntimeException {
    public PoisonPillDocumentException(String message) {
        super(message);
    }

    public PoisonPillDocumentException(String message, Throwable cause) {
        super(message, cause);
    }
}
