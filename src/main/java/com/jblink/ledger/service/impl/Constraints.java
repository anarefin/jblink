package com.jblink.ledger.service.impl;

/** Recognises which constraint a database failure violated (06 §2: by name, never by message). */
final class Constraints {

  private Constraints() {}

  static boolean violates(Throwable e, String constraint) {
    for (Throwable t = e; t != null; t = t.getCause()) {
      if (t instanceof org.hibernate.exception.ConstraintViolationException c
          && constraint.equals(c.getConstraintName())) {
        return true;
      }
    }
    return false;
  }
}
