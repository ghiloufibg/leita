package dev.leita.rest;

/** The request is syntactically fine JSON but not something the API accepts. */
final class BadRequestException extends RuntimeException {

  BadRequestException(final String message) {
    super(message);
  }
}
